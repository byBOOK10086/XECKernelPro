package me.weishu.kernelsu.ui.screen.tools

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * 自动下拉最新云端密钥箱：App 启动后按用户设置的间隔（默认 6 小时）从
 * [me.weishu.kernelsu.data.cloud.CloudLinks.KEYBOX_URLS] 拉取云端密钥箱，
 * 用和密钥池完全相同的本地校验（XML 结构、私钥配对、证书链、有效期）过滤，
 * 把最新有效箱缓存到 filesDir/cloud_keybox/latest.xml。
 *
 * 自动应用条件：
 *  - 用户已手动应用过密钥池 / 云端签发（沿用原有授权）；或
 *  - 设备上的 live keybox 仍是随包箱 / 上一次自动应用的箱，且没有被用户
 *    自管标记（`.keybox-user-managed`）覆盖。
 * 用户自管箱或 hash 不认识的箱一律不动，避免覆盖自定义 keybox。
 */
internal object KeyboxAutoUpdater {
    private const val PREFS = "cloud_keybox_auto"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val KEY_LAST_APPLIED = "last_applied_id"
    private const val KEY_USER_MANAGED = "user_managed"
    private const val KEY_CACHED_ID = "cached_id"
    private const val KEY_CACHED_EXPIRES = "cached_expires"
    private const val KEY_LAST_AUTO_SHA = "last_auto_sha"
    private const val KEY_AUTO_ENABLED = "auto_enabled"
    private const val KEY_INTERVAL_HOURS = "interval_hours"
    private const val CACHE_DIR = "cloud_keybox"
    private const val CACHE_FILE = "latest.xml"
    private const val DEFAULT_INTERVAL_HOURS = 6
    internal const val MIN_VALID_MS = 3L * 24 * 60 * 60 * 1000

    @Volatile
    private var checkedThisProcess = false

    /** 云端自动更新开关（默认开，保持 31462 之前的行为）。 */
    fun isAutoEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_ENABLED, true)

    fun setAutoEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_ENABLED, enabled).apply()
    }

    /** 自动更新间隔（小时），限制在 1~168；没设置过按 6 小时。 */
    fun intervalHours(context: Context): Int =
        prefs(context).getInt(KEY_INTERVAL_HOURS, DEFAULT_INTERVAL_HOURS).coerceIn(1, 168)

    fun setIntervalHours(context: Context, hours: Int) {
        prefs(context).edit().putInt(KEY_INTERVAL_HOURS, hours.coerceIn(1, 168)).apply()
    }

    /** 用户在密钥池里手动应用了一份云端箱子；从此允许自动跟随更新。 */
    fun onManualApply(context: Context, id: String) {
        prefs(context).edit()
            .putBoolean(KEY_USER_MANAGED, true)
            .putString(KEY_LAST_APPLIED, id)
            .apply()
    }

    /**
     * 用户从本地文件导入自带 keybox：这份箱子从此只由用户自己换。
     *
     * 与 [onManualApply] 的区别是**不**置 user_managed：自动更新只认
     * "手动应用过云端箱"这一种授权，自带箱一旦被自动换成云端的，就等于用户的自定义
     * 失效。清掉 last_auto_sha 是为了防止旧记录碰巧与新箱同哈希时又把授权算回来。
     */
    fun onCustomImport(context: Context, id: String) {
        prefs(context).edit()
            .putBoolean(KEY_USER_MANAGED, false)
            .putString(KEY_LAST_APPLIED, id)
            .remove(KEY_LAST_AUTO_SHA)
            .apply()
    }

    /**
     * 返回本次自动应用的箱子 id；没有拉取/没有更新的可用箱/未获授权时返回 null。
     * 全程静默，任何异常都不冒泡到首页。
     */
    suspend fun maybeUpdate(context: Context): String? = withContext(Dispatchers.IO) {
        if (!isAutoEnabled(context)) return@withContext null
        if (checkedThisProcess) return@withContext null
        checkedThisProcess = true
        val prefs = prefs(context)
        val now = System.currentTimeMillis()
        val intervalMs = intervalHours(context) * 60L * 60L * 1000L
        if (now - prefs.getLong(KEY_LAST_CHECK, 0L) < intervalMs) return@withContext null

        // 拉取失败/为空只推迟一个短重试窗口，不占用完整检查间隔：开机早期网络
        // 未就绪时的一次失败，不应该把接下来 6 小时的全部自动换箱都抑制掉。
        val candidates = runCatching { KeyboxPoolRepository.fetchCloudCandidates() }.getOrNull()
        val newest = pickAutoCandidate(candidates.orEmpty(), now)
        if (newest == null) {
            prefs.edit().putLong(KEY_LAST_CHECK, now - intervalMs + FAILURE_RETRY_MS).apply()
            return@withContext null
        }
        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
        runCatching { cache(context, prefs, newest) }

        val manual = prefs.getBoolean(KEY_USER_MANAGED, false)
        val live = if (!manual) {
            runCatching { KeyboxPoolRepository.liveKeyboxState() }.getOrNull()
        } else {
            null
        }
        val lastAuto = prefs.getString(KEY_LAST_AUTO_SHA, null)
        val bundled = if (!manual && live != null && !live.userManaged) bundledSha(context) else null
        val autoAllowed = manual || (live != null && !live.userManaged && live.sha256 != null &&
            (live.sha256 == bundled || live.sha256 == lastAuto))
        if (!autoAllowed) return@withContext null

        val newestSha = sha256(newest.bytes())
        if (live?.sha256 == newestSha) {
            // Already the exact box we would install; remember it so a later
            // upstream rotation can distinguish it from a user-custom box.
            prefs.edit().putString(KEY_LAST_AUTO_SHA, newestSha).apply()
            return@withContext null
        }
        if (prefs.getString(KEY_LAST_APPLIED, null) == newest.id) return@withContext null
        val applied = runCatching { KeyboxPoolRepository.apply(context, newest) }.getOrDefault(false)
        if (!applied) return@withContext null
        prefs.edit()
            .putString(KEY_LAST_APPLIED, newest.id)
            .putString(KEY_LAST_AUTO_SHA, newestSha)
            .apply()
        // Applying writes the carrier's user-managed marker; keep the explicit
        // preference in sync so subsequent rotations continue automatically.
        if (!manual) onManualApply(context, newest.id)
        newest.id
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun bundledSha(context: Context): String? = runCatching {
        context.assets.open("xec_keybox.xml").use { sha256(it.readBytes()) }
    }.getOrNull()

    /** 把云端最新箱落盘，供诊断/离线查看；不参与运行时选择。 */
    private fun cache(context: Context, prefs: android.content.SharedPreferences, candidate: KeyboxPoolRepository.Candidate) {
        val dir = File(context.filesDir, CACHE_DIR).apply { mkdirs() }
        File(dir, CACHE_FILE).writeBytes(candidate.bytes())
        prefs.edit()
            .putString(KEY_CACHED_ID, candidate.id)
            .putLong(KEY_CACHED_EXPIRES, candidate.expiresAt)
            .apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 拉取/筛选失败后的短重试间隔（默认检查间隔仍由设置决定）。 */
    private const val FAILURE_RETRY_MS = 30L * 60L * 1000L
}

/**
 * 自动换箱的候选选择（纯函数，供单测固定语义）。
 *
 * 与引擎 `keybox-feed.sh` 一致：Google RKP（硬件链）优先于旧的 Google RSA 根；
 * 同根类型再比到期时间，避免自动更新把 RKP 降级成旧根；候选必须当前有效且剩余
 * 时间不少于 [MIN_VALID_MS]。
 */
internal fun pickAutoCandidate(
    candidates: List<KeyboxPoolRepository.Candidate>,
    now: Long,
): KeyboxPoolRepository.Candidate? = candidates
    .filter { it.isCurrent(now) && it.expiresAt - now >= KeyboxAutoUpdater.MIN_VALID_MS }
    .sortedWith(
        compareByDescending<KeyboxPoolRepository.Candidate> { it.isRkp }
            .thenByDescending { it.expiresAt },
    )
    .firstOrNull()
