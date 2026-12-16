package me.weishu.kernelsu.ui.util

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.data.cloud.KeyboxFeedPolicy
import me.weishu.kernelsu.ui.screen.tools.KeyboxAutoUpdater
import me.weishu.kernelsu.ui.screen.tools.KeyboxPoolRepository
import java.security.MessageDigest

/**
 * 云端 keybox 的「直接签发」。
 *
 * 和 yuri 那套 WebUI 的行为一致：从我们自己的镜像拉一份**现在有效**的 Google 链
 * 箱子，本地做完整校验（结构 / 私钥配对 / 证书链 / 有效期），过闸后写入引擎。
 *
 * 两道硬性策略（R-06/R-07/R-09）：
 *  - 真实 boot gate：手动/自动都只认真实 `.boot_gate` + boot_id；`manual=true` 不再
 *    绕过 boot 锁（审计指出旧行为会让伪回锁/真锁设备也写箱子）。
 *  - 云端源只允许 HTTPS：明文 HTTP 镜像由 [KeyboxFeedPolicy] 拦下并返回
 *    [Result.FeedBlocked]，不发起请求；内置/本地箱子的应用仍走密钥池。
 *
 * 不做任何本地自签：自签链不是 Google Key Attestation CA，过不了 Play Integrity
 * 的 STRONG，产品上已经否决。
 */
object KeyboxCloudIssue {

    private const val TAG = "KeyboxCloudIssue"
    private const val MIN_VALID_MS = 3L * 24 * 60 * 60 * 1000

    sealed interface Result {
        data class Installed(val expiresAt: Long, val keyCount: Int) : Result
        data object Latest : Result
        data class Skipped(val skip: KeyboxGate.Skip) : Result
        data class FeedBlocked(val reason: KeyboxFeedPolicy.BlockReason) : Result
        data class Failed(val reason: String) : Result
    }

    suspend fun issueLatest(context: Context, manual: Boolean = false): Result = withContext(Dispatchers.IO) {
        val skip = if (manual) KeyboxGate.checkManual() else KeyboxGate.check()
        if (skip != KeyboxGate.Skip.NONE) return@withContext Result.Skipped(skip)

        val now = System.currentTimeMillis()
        val fetched = runCatching { KeyboxPoolRepository.fetchCloudCandidates() }
            .getOrElse {
                Log.e(TAG, "fetch cloud candidates failed: ${it.javaClass.simpleName}")
                return@withContext Result.Failed("fetch:" + it.javaClass.simpleName)
            }
        fetched.blockReason?.let { reason ->
            // R-09: 非 HTTPS / 空地址不发起请求；把明确原因交给 UI/日志，不静默失败。
            Log.w(TAG, "cloud keybox feed blocked: ${reason.name}")
            return@withContext Result.FeedBlocked(reason)
        }
        val candidates = fetched.candidates
        val newest = candidates
            .firstOrNull { it.isCurrent(now) && it.expiresAt - now >= MIN_VALID_MS }
            ?: run {
                Log.w(TAG, "no usable cloud candidate among ${candidates.size} parsed")
                return@withContext Result.Failed("no-candidate")
            }

        // OMK 1.3.0 只认 EC-only：池里的长期回退箱是 EC+RSA 双条目，整份写进去会被
        // OMK 判无效并退回 AOSP 模板。这里先剥掉 RSA，只留 EC 条目。
        val ecOnly = KeyboxPoolRepository.ecOnlyXml(newest.bytes())
            ?: return@withContext Result.Failed("omk-incompatible")
        // OMK 引擎副本（/data/misc/keystore/omk/keybox.xml）与 carrier 的格式不同：
        // carrier 是 PKCS#8 EC-only，OMK 是 SEC1 EC-only。判断“已经是最新”必须
        // 两份都比：只看 carrier 会在“carrier 写成功、OMK 写失败”后误报成功，
        // 引擎实际仍在用旧箱子。
        val ecOnlySec1 = KeyboxPoolRepository.ecOnlySec1Xml(newest.bytes()) ?: ecOnly
        val live = KeyboxPoolRepository.liveKeyboxState()
        val same = live?.sha256 != null && live.sha256 == sha256(ecOnly) &&
            live.omkSha256 != null && live.omkSha256 == sha256(ecOnlySec1)
        if (same) return@withContext Result.Latest

        val failure = runCatching { KeyboxPoolRepository.applyDetailed(context, newest) }
            .getOrElse { error ->
                // apply 内部已尽量把各类失败折成固定失败码；真正漏出来的异常只记录
                // 类名，绝不把可能夹带路径/内容的异常消息写到日志。
                Log.e(TAG, "apply threw ${error.javaClass.simpleName}")
                return@withContext Result.Failed("exception:" + error.javaClass.simpleName)
            }
        if (failure != null) {
            KeyboxGate.skipForFailureCode(failure)?.let { changed ->
                Log.w(TAG, "apply skipped by boot gate: $failure")
                return@withContext Result.Skipped(changed)
            }
            Log.e(TAG, "apply failed at $failure")
            return@withContext Result.Failed(failure)
        }
        KeyboxAutoUpdater.onManualApply(context, newest.id)
        // 候选箱的 keyCount 是云端原始条目数（Yurikey58 为 EC+RSA=2）；OMK 实际写入的是
        // EC-only 版本，成功提示应按真正落盘的 EC 条目数显示，避免用户误以为写了双钥。
        val appliedKeyCount = Regex("<Key\\s").findAll(ecOnly.toString(Charsets.UTF_8)).count()
        Result.Installed(newest.expiresAt, appliedKeyCount.coerceAtLeast(1))
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
