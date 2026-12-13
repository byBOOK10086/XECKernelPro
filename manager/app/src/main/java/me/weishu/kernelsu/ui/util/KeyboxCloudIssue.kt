package me.weishu.kernelsu.ui.util

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.ui.screen.tools.KeyboxAutoUpdater
import me.weishu.kernelsu.ui.screen.tools.KeyboxPoolRepository
import java.security.MessageDigest

/**
 * 云端 keybox 的「直接签发」。
 *
 * 和 yuri 那套 WebUI 的行为一致：从我们自己的镜像拉一份**现在有效**的 Google 链
 * 箱子，本地做完整校验（结构 / 私钥配对 / 证书链 / 有效期），过三道闸后写入引擎。
 *
 * 不做任何本地自签：自签链不是 Google Key Attestation CA，过不了 Play Integrity
 * 的 STRONG，产品上已经否决。
 */
object KeyboxCloudIssue {

    private const val MIN_VALID_MS = 3L * 24 * 60 * 60 * 1000

    sealed interface Result {
        data class Installed(val expiresAt: Long, val keyCount: Int, val source: String) : Result
        data object Latest : Result
        data class Skipped(val skip: KeyboxGate.Skip) : Result
        data class Failed(val reason: String) : Result
    }

    suspend fun issueLatest(context: Context, manual: Boolean = false): Result = withContext(Dispatchers.IO) {
        val skip = if (manual) KeyboxGate.checkManual() else KeyboxGate.check()
        if (skip != KeyboxGate.Skip.NONE) return@withContext Result.Skipped(skip)

        val now = System.currentTimeMillis()
        val candidates = runCatching { KeyboxPoolRepository.fetchCloudCandidates() }
            .getOrElse { return@withContext Result.Failed(it.javaClass.simpleName) }
        val newest = candidates
            .firstOrNull { it.isCurrent(now) && it.expiresAt - now >= MIN_VALID_MS }
            ?: return@withContext Result.Failed("no-candidate")

        // OMK 1.3.0 只认 EC-only：池里的长期回退箱是 EC+RSA 双条目，整份写进去会被
        // OMK 判无效并退回 AOSP 模板。这里先剥掉 RSA，只留 EC 条目。
        val ecOnly = KeyboxPoolRepository.ecOnlyXml(newest.bytes())
            ?: return@withContext Result.Failed("omk-incompatible")
        val live = KeyboxPoolRepository.liveKeyboxState()
        val same = live?.sha256 != null && live.sha256 == sha256(ecOnly)
        if (same) return@withContext Result.Latest

        if (!KeyboxPoolRepository.apply(context, newest)) {
            return@withContext Result.Failed("apply-failed")
        }
        KeyboxAutoUpdater.onManualApply(context, newest.id)
        // 候选箱的 keyCount 是云端原始条目数（Yurikey58 为 EC+RSA=2）；OMK 实际写入的是
        // EC-only 版本，成功提示应按真正落盘的 EC 条目数显示，避免用户误以为写了双钥。
        val appliedKeyCount = Regex("<Key\\s").findAll(ecOnly.toString(Charsets.UTF_8)).count()
        Result.Installed(newest.expiresAt, appliedKeyCount.coerceAtLeast(1), newest.source)
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
