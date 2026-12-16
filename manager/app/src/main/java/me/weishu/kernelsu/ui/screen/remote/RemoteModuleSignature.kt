package me.weishu.kernelsu.ui.screen.remote

import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * 远程模块分享的发布签名校验（审计 S-05）。
 *
 * 只有携带 XEC 发布密钥 ECDSA P-256 签名的链接才允许“一键 root 刷入”；
 * 未签名或签名不符的链接只允许把 zip 保存到公共下载目录，由用户到模块页手动选择安装。
 * 签名覆盖规范串 `xec-remote-v1\n<url>\n<sha256>\n<plan>`（plan 为空串），
 * 私钥不入库，签发工具见 `scripts/sign_remote_module.py` 与 `docs/remote-module-signing.md`。
 *
 * 注意：摘要+签名绑定的是“发布者签名”，不是凭据；持有私钥的发布者仍可签发任意模块，
 * 这与发布流程的信任边界一致（私钥离线保存，泄露后需轮换内置公钥并重新发版）。
 */
object RemoteModuleSignature {
    // XEC remote module release public key (ECDSA P-256 SPKI, base64).
    internal const val PINNED_PUBLIC_KEY_B64 =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEFAJ0h14SPPY4AvXgsH0LfdJxEchhJy05mPqbYOJj+bsiUWAwxy/2vpvYC1BSHVJJEFt7O7WapbUjcyii9uZ7rA=="

    fun canonical(url: String, sha256: String, planText: String): ByteArray =
        ("xec-remote-v1\n" + url.trim() + "\n" + sha256.trim().lowercase() + "\n" + planText.trim())
            .toByteArray(Charsets.UTF_8)

    fun canonical(entry: RemoteEntry): ByteArray? {
        val sha = entry.sha256 ?: return null
        return canonical(entry.url, sha, entry.planText)
    }

    internal fun verify(
        entry: RemoteEntry,
        publicKeySpkiB64: String = PINNED_PUBLIC_KEY_B64,
    ): Boolean {
        val signature = entry.signature ?: return false
        val payload = canonical(entry) ?: return false
        return runCatching {
            // java.util.Base64 works both on Android (API 26+, minSdk 31) and on the JVM tests.
            val der = Base64.getUrlDecoder().decode(signature)
            val key = KeyFactory.getInstance("EC")
                .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicKeySpkiB64)))
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(payload)
                verify(der)
            }
        }.getOrDefault(false)
    }
}
