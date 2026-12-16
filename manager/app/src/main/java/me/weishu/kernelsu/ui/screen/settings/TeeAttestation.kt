package me.weishu.kernelsu.ui.screen.settings

import android.os.Build
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec

/**
 * 现场取硬件证明：生成带 attestation challenge 的密钥，解析证书里的 KeyDescription。
 *
 * 首页健康度（R-08）需要把「一次真实验证」纳入判断，但每次 Home 刷新都去 KeyStore
 * 生成/删除密钥会明显拖慢刷新并反复打扰 KeyMint；因此提供 [probeCached]：进程内缓存
 * 90 秒，手动诊断（设置页按钮）仍走 [probe] 强制取最新结果并刷新缓存。
 */
object TeeAttestation {

    private const val ALIAS = "xec_tee_probe"
    private const val KEY_DESCRIPTION_OID = "1.3.6.1.4.1.11129.2.1.17"
    internal const val CACHE_TTL_MS = 90_000L

    /** 进程内证明结果缓存（纯逻辑，便于单测 TTL 与时钟回退）。 */
    internal class AttestationCache(private val ttlMs: Long = CACHE_TTL_MS) {
        private var cached: Result? = null
        private var cachedAtMs: Long = 0L

        @Synchronized
        fun get(nowMs: Long): Result? {
            val value = cached ?: return null
            return value.takeIf { nowMs - cachedAtMs in 0..ttlMs }
        }

        @Synchronized
        fun put(nowMs: Long, value: Result) {
            cached = value
            cachedAtMs = nowMs
        }

        @Synchronized
        fun clear() {
            cached = null
            cachedAtMs = 0L
        }
    }

    private val cache = AttestationCache(CACHE_TTL_MS)
    private val probeLock = Mutex()

    /** KeyDescription 的 SecurityLevel 枚举。 */
    object Level {
        const val SOFTWARE = KeyDescription.Level.SOFTWARE
        const val TEE = KeyDescription.Level.TEE
        const val STRONGBOX = KeyDescription.Level.STRONGBOX
        const val UNKNOWN = KeyDescription.Level.UNKNOWN
    }

    /** verifiedBootState 枚举（AOSP VerifiedBootState）。 */
    object BootState {
        const val VERIFIED = KeyDescription.BootState.VERIFIED
        const val SELF_SIGNED = KeyDescription.BootState.SELF_SIGNED
        const val UNVERIFIED = KeyDescription.BootState.UNVERIFIED
        const val FAILED = KeyDescription.BootState.FAILED
        const val UNKNOWN = KeyDescription.BootState.UNKNOWN
    }

    data class Result(
        val ok: Boolean,
        val backend: String,
        val securityLevel: Int,
        val keymasterLevel: Int,
        val verifiedBootState: Int,
        val deviceLocked: Boolean?,
        val osVersion: Int?,
        val osPatchLevel: Int?,
        val chainSize: Int,
        val chainSubjects: List<String>,
        val googleRoot: Boolean,
        val error: String?,
    ) {
        val levelText: String
            get() = when (securityLevel) {
                Level.SOFTWARE -> "软件证明"
                Level.TEE -> "TEE"
                Level.STRONGBOX -> "StrongBox"
                else -> "未知"
            }

        val bootText: String
            get() = when (verifiedBootState) {
                BootState.VERIFIED -> "已验证"
                BootState.SELF_SIGNED -> "自签名"
                BootState.UNVERIFIED -> "未验证（已解锁）"
                BootState.FAILED -> "验证失败"
                else -> "未知"
            }
    }

    /**
     * 现场要一张硬件证明（强制取最新结果并更新缓存）。TEE（EC）先试；TEE 不可用再试
     * StrongBox —— 有些机器把两类密钥库挂在不同的 KeyMint 实例上，一个坏另一个还好。
     */
    suspend fun probe(): Result = withContext(Dispatchers.IO) {
        probeLock.withLock {
            probeFresh().also { cache.put(SystemClock.elapsedRealtime(), it) }
        }
    }

    /**
     * 健康度刷新用的缓存探针：90 秒内直接复用上一次证明结果，过期后才重新挑战。
     * 并发调用由 [probeLock] 合并，避免 Home 多次刷新同时生成密钥。
     */
    suspend fun probeCached(): Result = withContext(Dispatchers.IO) {
        cache.get(SystemClock.elapsedRealtime())?.let { return@withContext it }
        probeLock.withLock {
            cache.get(SystemClock.elapsedRealtime())?.let { return@withLock it }
            probeFresh().also { cache.put(SystemClock.elapsedRealtime(), it) }
        }
    }

    private fun probeFresh(): Result {
        val tee = tryProbe(strongBox = false)
        if (tee.ok) return tee
        val sb = tryProbe(strongBox = true)
        return when {
            sb.ok -> sb
            // 两次都失败：把 TEE 的报错留下（StrongBox 多半只是"这台机器没有"）。
            tee.error?.contains("StrongBox", ignoreCase = true) == true -> sb
            else -> tee
        }
    }

    private fun tryProbe(strongBox: Boolean): Result = try {
        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setAttestationChallenge(ByteArray(32).also { SecureRandom().nextBytes(it) })
            .apply { if (strongBox) setIsStrongBoxBacked(true) }
            .build()
        kpg.initialize(spec)
        kpg.generateKeyPair()
        val chain = try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getCertificateChain(ALIAS) as? Array<*>)
                ?.filterIsInstance<X509Certificate>()
                .orEmpty()
        } finally {
            runCatching {
                KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS)
            }
        }
        parse(strongBox, chain)
    } catch (e: StrongBoxUnavailableException) {
        failure(strongBox, "这台机器没有 StrongBox（${e.javaClass.simpleName}）")
    } catch (e: Throwable) {
        failure(strongBox, "${e.javaClass.simpleName}: ${e.message ?: "无错误信息"}")
    }

    private fun failure(strongBox: Boolean, reason: String) = Result(
        ok = false,
        backend = if (strongBox) "StrongBox" else "TEE",
        securityLevel = Level.UNKNOWN,
        keymasterLevel = Level.UNKNOWN,
        verifiedBootState = BootState.UNKNOWN,
        deviceLocked = null,
        osVersion = null,
        osPatchLevel = null,
        chainSize = 0,
        chainSubjects = emptyList(),
        googleRoot = false,
        error = reason,
    )

    private fun parse(strongBox: Boolean, chain: List<X509Certificate>): Result {
        if (chain.isEmpty()) return failure(strongBox, "keystore 没有返回证书链")
        val leaf = chain.first()
        val desc = readKeyDescription(leaf)
        val subjects = chain.mapNotNull { it.subjectX500Principal?.name }
        val googleRoot = chain.any { cert ->
            val dn = cert.subjectX500Principal?.name.orEmpty()
            dn.contains("Google Hardware Attestation Root", ignoreCase = true) ||
                dn.contains("O=Google", ignoreCase = true)
        }
        return Result(
            ok = true,
            backend = if (strongBox) "StrongBox" else "TEE",
            securityLevel = desc?.securityLevel ?: Level.UNKNOWN,
            keymasterLevel = desc?.keymasterLevel ?: Level.UNKNOWN,
            verifiedBootState = desc?.verifiedBootState ?: BootState.UNKNOWN,
            deviceLocked = desc?.deviceLocked,
            osVersion = desc?.osVersion,
            osPatchLevel = desc?.osPatchLevel,
            chainSize = chain.size,
            chainSubjects = subjects,
            googleRoot = googleRoot,
            error = if (desc == null) {
                "证书里没有 KeyDescription 扩展（1.3.6.1.4.1.11129.2.1.17）：" +
                    "这张证不是硬件密钥库签出来的"
            } else {
                null
            },
        )
    }

    // ------------------------------------------------------------------ KeyDescription

    /**
     * 从叶子证书里取出 KeyDescription。解析本体在 [KeyDescription]（纯 Kotlin，可单测）。
     *
     * `getExtensionValue()` 返回的是 **DER OCTET STRING 包着 KeyDescription**（X.509
     * 扩展的规矩），所以要先剥一层 OCTET STRING 再交给解析器。
     */
    private fun readKeyDescription(cert: X509Certificate): KeyDescription.Parsed? = try {
        val raw = cert.getExtensionValue(KEY_DESCRIPTION_OID) ?: return null
        val octets = KeyDescription.unwrapOctetString(raw) ?: return null
        KeyDescription.parse(octets)
    } catch (_: Throwable) {
        null
    }

    /** 给 UI 用的一句话结论。 */
    fun summary(result: Result, keyboxTrusted: Boolean?): String {
        if (!result.ok) return "取不到硬件证明：${result.error ?: "未知原因"}"
        val teePart = when (result.securityLevel) {
            Level.SOFTWARE -> "软件证明（TEE 未参与）"
            Level.TEE -> "硬件 TEE 证明"
            Level.STRONGBOX -> "StrongBox 证明"
            else -> "安全级别未知"
        }
        val kb = when (keyboxTrusted) {
            true -> "keybox 可信"
            false -> "keybox 不可信/无效"
            null -> "keybox 未知"
        }
        val boot = when (result.verifiedBootState) {
            BootState.VERIFIED -> "锁已回锁"
            BootState.UNVERIFIED, BootState.SELF_SIGNED -> "BL 呈解锁态"
            BootState.FAILED -> "验证失败"
            else -> "锁态未知"
        }
        return "$teePart · $boot · $kb"
    }

    /** 只用于日志/诊断面板，判断当前系统版本是否支持我们探测的属性。 */
    fun apiLevel(): Int = Build.VERSION.SDK_INT
}
