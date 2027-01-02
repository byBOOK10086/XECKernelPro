package me.weishu.kernelsu.ui.util

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import me.weishu.kernelsu.core.editAndCommit
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 上传账号 / 口令的运行时存储（审计 S-1）。
 *
 * 上传账号不再由 CI secret 注入 `BuildConfig` 后编译进 APK（R8 会把常量折进 DEX
 * 字符串池，发布包等于明文公开口令）。改为用户在管理器「设置 → 上传账号」里填写，
 * 本对象负责加密落盘：
 *
 *  - 密钥：AndroidKeyStore 内生成的 AES-256-GCM 密钥（不可导出）；
 *  - 密文：账号 + 口令序列化后整体加密，只把 ciphertext 和 IV 写进本应用私有的
 *    SharedPreferences；明文口令不落盘、不进日志、不进 `toString()`；
 *  - 失败关闭：Keystore 不可用或密文损坏时 [load] 返回 null，[save] 返回 false，
 *    **不会**回落到明文 SharedPreferences。
 *
 * 账号/口令的生命周期由用户控制；[clear] 会删除本机保存的密文（保留 Keystore
 * 密钥以便下次保存复用）。服务端仍应把该账号限制为仅可写 `/uploads`，并在
 * 泄露/轮换后撤销旧会话。
 */
object UploadCredentials {
    /** 校验失败原因；[validate] 返回 null 表示输入可用。 */
    enum class ValidationError { EMPTY_USER, EMPTY_PASS }

    /**
     * 已保存的上传账号。刻意不用 data class：默认生成的 toString() 会带上口令，
     * 一旦被日志/异常打印就泄露；这里统一脱敏。
     */
    class Account(val user: String, val pass: String) {
        override fun toString(): String = "Account(user=$user, pass=<redacted>)"
    }

    private const val PREFS = "xec_upload_credentials"
    private const val KEY_CIPHER = "account_cipher"
    private const val KEY_IV = "account_iv"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "xec_upload_credentials_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128

    /**
     * 纯校验（可单测）：账号、口令都必须非空；账号按去掉首尾空白后的结果判断。
     * 返回 [ValidationError]，合法时返回 null。
     */
    fun validate(user: String, pass: String): ValidationError? = when {
        user.isBlank() -> ValidationError.EMPTY_USER
        pass.isBlank() -> ValidationError.EMPTY_PASS
        else -> null
    }

    /** 本机是否已保存可解密的上传账号。 */
    fun isConfigured(context: Context): Boolean = load(context) != null

    /**
     * 加密保存账号口令（账号 trim 后保存）。返回 false 表示 Keystore 不可用、
     * 写入失败或输入不合法；此时不会写入任何明文凭据。
     */
    fun save(context: Context, user: String, pass: String): Boolean {
        val cleanUser = user.trim()
        if (validate(cleanUser, pass) != null) return false
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, keystoreKey())
            val payload = JSONObject()
                .put("user", cleanUser)
                .put("pass", pass)
                .toString()
            val encrypted = cipher.doFinal(payload.toByteArray(Charsets.UTF_8))
            prefs(context).editAndCommit {
                putString(KEY_CIPHER, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                putString(KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            }
        }.getOrDefault(false)
    }

    /**
     * 读取已保存的账号口令。未保存、Keystore 不可用、密钥失效或密文损坏时返回
     * null；绝不回落到明文存储，也不记录口令。
     */
    fun load(context: Context): Account? = runCatching {
        val prefs = prefs(context)
        val encrypted = prefs.getString(KEY_CIPHER, null) ?: return null
        val iv = prefs.getString(KEY_IV, null) ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            keystoreKey(),
            GCMParameterSpec(GCM_TAG_BITS, Base64.decode(iv, Base64.NO_WRAP)),
        )
        val payload = String(
            cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)),
            Charsets.UTF_8,
        )
        val json = JSONObject(payload)
        val user = json.optString("user").trim()
        val pass = json.optString("pass")
        if (validate(user, pass) != null) null else Account(user, pass)
    }.getOrNull()

    /** 清除已保存的账号口令密文（不删除 Keystore 密钥，下次保存可复用）。 */
    fun clear(context: Context) {
        prefs(context).edit(commit = true) {
            remove(KEY_CIPHER)
            remove(KEY_IV)
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun keystoreKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}
