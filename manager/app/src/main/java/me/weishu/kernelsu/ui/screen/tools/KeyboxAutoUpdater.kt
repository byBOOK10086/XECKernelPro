package me.weishu.kernelsu.ui.screen.tools

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.data.cloud.CloudLinks
import me.weishu.kernelsu.data.cloud.KeyboxFeedPolicy
import me.weishu.kernelsu.ui.util.KeyboxGate
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 自动下拉最新云端密钥箱：App 启动后按用户设置的间隔（默认 6 小时）从
 * [CloudLinks.KEYBOX_URLS] 拉取云端密钥箱，用和密钥池完全相同的本地校验
 * （XML 结构、私钥配对、证书链、有效期）过滤，把最新有效箱缓存到
 * filesDir/cloud_keybox/latest.xml。
 *
 * R-06/R-07：自动路径**从不绕过闸门**——先看真实 `.boot_gate` + boot_id（[KeyboxGate]），
 * 只有明确 ALLOWED 才继续；最终写入走 [KeyboxPoolRepository.applyDetailed]，事务内部还会
 * 再次复核 gate 并持有对象级 Mutex。被 gate 或 HTTPS 端点策略拦下时返回
 * [Outcome.Skipped]/[Outcome.FeedBlocked] 并记录 `lastOutcome`（WebUI 日志/状态可见），
 * 绝不静默写箱子。
 *
 * R-09：只允许 HTTPS 云端源；当前 `CloudLinks.KEYBOX_URLS` 是明文 HTTP 镜像，策略会
 * 在联网前直接拦下并记录 Skipped；本地/内置 keybox 的列出与应用不受影响。
 *
 * 自动应用条件：
 *  - 用户已手动应用过密钥池 / 云端签发（沿用原有授权）；或
 *  - 设备上的 live keybox 仍是随包箱 / 上一次自动应用的箱，且没有被用户
 *    自管标记（`.keybox-user-managed`）覆盖。
 * 用户自管箱或 hash 不认识的箱一律不动，避免覆盖自定义 keybox。
 */
internal object KeyboxAutoUpdater {
    private const val TAG = "KeyboxAutoUpdater"
    private const val PREFS = "cloud_keybox_auto"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val KEY_LAST_APPLIED = "last_applied_id"
    private const val KEY_USER_MANAGED = "user_managed"
    private const val KEY_CACHED_ID = "cached_id"
    private const val KEY_CACHED_EXPIRES = "cached_expires"
    private const val KEY_LAST_AUTO_SHA = "last_auto_sha"
    private const val KEY_AUTO_ENABLED = "auto_enabled"
    private const val KEY_INTERVAL_HOURS = "interval_hours"
    private const val KEY_LAST_OUTCOME = "last_outcome"
    private const val KEY_LAST_OUTCOME_AT = "last_outcome_at"
    private const val CACHE_DIR = "cloud_keybox"
    private const val CACHE_FILE = "latest.xml"
    private const val DEFAULT_INTERVAL_HOURS = 6
    internal const val MIN_VALID_MS = 3L * 24 * 60 * 60 * 1000

    /** 自动更新一次的可见结果；Home/WebUI 可据此记录状态，而不是只看 null。 */
    sealed interface Outcome {
        data class Applied(val id: String) : Outcome
        data class Skipped(val skip: KeyboxGate.Skip) : Outcome
        data class FeedBlocked(val reason: KeyboxFeedPolicy.BlockReason) : Outcome
        data class Failed(val reason: String) : Outcome
        data object None : Outcome
    }

    @Volatile
    private var checkedThisProcess = false
    private val updateMutex = Mutex()

    /** 单测用：清掉进程级“已成功检查”记忆（正常路径只在成功检查后置位）。 */
    internal fun resetProcessStateForTest() {
        checkedThisProcess = false
    }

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

    /** 最近一次自动更新的可见结果（固定 token + 时间），供 WebUI 日志/状态展示。 */
    fun lastOutcome(context: Context): String? {
        val prefs = prefs(context)
        val outcome = prefs.getString(KEY_LAST_OUTCOME, null)?.takeIf { it.isNotBlank() } ?: return null
        val at = prefs.getLong(KEY_LAST_OUTCOME_AT, 0L)
        if (at <= 0L) return outcome
        return outcome + " @ " + SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(at))
    }

    /**
     * 执行一次自动检查/更新。并发调用（Home 首次组合与 rootReady 重试）由 [updateMutex]
     * 串行；返回本次结果，全程不把异常冒泡到首页。
     *
     * @param force 忽略本进程“已成功检查”记忆与检查间隔（手动重试）；仍然必须通过
     *              HTTPS feed 策略与真实 boot gate。
     * @param now / feedUrls / gate / fetch / apply / live 为测试注入点，生产调用只用默认值。
     */
    suspend fun maybeUpdate(
        context: Context,
        force: Boolean = false,
        now: () -> Long = { System.currentTimeMillis() },
        feedUrls: List<String> = CloudLinks.KEYBOX_URLS,
        gate: suspend () -> KeyboxGate.Evaluation = { KeyboxGate.evaluate() },
        fetch: suspend () -> KeyboxPoolRepository.CloudFetch = {
            KeyboxPoolRepository.fetchCloudCandidates()
        },
        apply: suspend (KeyboxPoolRepository.Candidate) -> String? = {
            KeyboxPoolRepository.applyDetailed(context, it)
        },
        live: suspend () -> KeyboxPoolRepository.LiveKeyboxState? = {
            KeyboxPoolRepository.liveKeyboxState()
        },
    ): Outcome = updateMutex.withLock {
        withContext(Dispatchers.IO) {
            maybeUpdateLocked(context, force, now, feedUrls, gate, fetch, apply, live)
        }
    }

    private suspend fun maybeUpdateLocked(
        context: Context,
        force: Boolean,
        nowFn: () -> Long,
        feedUrls: List<String>,
        gateFn: suspend () -> KeyboxGate.Evaluation,
        fetchFn: suspend () -> KeyboxPoolRepository.CloudFetch,
        applyFn: suspend (KeyboxPoolRepository.Candidate) -> String?,
        liveFn: suspend () -> KeyboxPoolRepository.LiveKeyboxState?,
    ): Outcome {
        if (!isAutoEnabled(context)) return Outcome.None
        if (checkedThisProcess && !force) return Outcome.None
        val prefs = prefs(context)
        val now = nowFn()
        val intervalMs = intervalHours(context) * 60L * 60L * 1000L
        if (!force && now - prefs.getLong(KEY_LAST_CHECK, 0L) < intervalMs) return Outcome.None

        // R-09: HTTPS 端点策略挡在联网之前；当前只有明文 HTTP 镜像时直接 Skipped 并记录。
        val selection = KeyboxFeedPolicy.select(feedUrls)
        if (selection.allowed.isEmpty()) {
            val reason = selection.primaryBlock ?: KeyboxFeedPolicy.BlockReason.NO_ENDPOINT
            recordOutcome(prefs, "skipped:feed-${reason.name.lowercase(Locale.ROOT)}", now)
            markRetryWindow(prefs, now, intervalMs)
            Log.w(TAG, "auto keybox update skipped: feed policy ${reason.name}")
            return Outcome.FeedBlocked(reason)
        }

        // R-06: 自动写路径必须先通过真实 boot gate（.boot_gate + boot_id），失败关闭。
        val gate = try {
            gateFn()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            KeyboxGate.Evaluation(KeyboxGate.Verdict.UNKNOWN, detail = "gate probe threw")
        }
        if (!gate.allowed) {
            recordOutcome(prefs, "skipped:${gate.skip.name.lowercase(Locale.ROOT)}", now)
            if (gate.noRoot || gate.verdict == KeyboxGate.Verdict.UNKNOWN) {
                // 开机早期 root / boot gate 还没就绪：不消耗本进程唯一一次机会，
                // 留给 HomeViewModel 的 rootReady 重试；下次调用会重新判定。
                Log.i(TAG, "auto keybox update deferred: gate=${gate.verdict} detail=${gate.detail}")
                return Outcome.Skipped(gate.skip)
            }
            markRetryWindow(prefs, now, intervalMs)
            Log.w(TAG, "auto keybox update skipped: gate ${gate.verdict} (${gate.detail})")
            return Outcome.Skipped(gate.skip)
        }

        // 拉取失败/为空只推迟一个短重试窗口，不占用完整检查间隔：开机早期网络
        // 未就绪时的一次失败，不应该把接下来 6 小时的全部自动换箱都抑制掉。
        val fetched = try {
            fetchFn()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (fetched == null) {
            markRetryWindow(prefs, now, intervalMs)
            return Outcome.Failed("fetch")
        }
        fetched.blockReason?.let { reason ->
            recordOutcome(prefs, "skipped:feed-${reason.name.lowercase(Locale.ROOT)}", now)
            markRetryWindow(prefs, now, intervalMs)
            Log.w(TAG, "auto keybox update skipped: feed policy ${reason.name}")
            return Outcome.FeedBlocked(reason)
        }
        val newest = pickAutoCandidate(fetched.candidates, now)
        if (newest == null) {
            markRetryWindow(prefs, now, intervalMs)
            return Outcome.None
        }
        runCatching { cache(context, prefs, newest) }

        val manual = prefs.getBoolean(KEY_USER_MANAGED, false)
        val live = if (!manual) {
            runCatching { liveFn() }.getOrNull()
        } else {
            null
        }
        val lastAuto = prefs.getString(KEY_LAST_AUTO_SHA, null)
        val bundled = if (!manual && live != null && !live.userManaged) bundledSha(context) else null
        val autoAllowed = manual || (live != null && !live.userManaged && live.sha256 != null &&
            (live.sha256 == bundled || live.sha256 == lastAuto))
        if (!autoAllowed) {
            markChecked(prefs, now)
            return Outcome.None
        }

        val newestSha = sha256(newest.bytes())
        if (live?.sha256 == newestSha) {
            // Already the exact box we would install; remember it so a later
            // upstream rotation can distinguish it from a user-custom box.
            prefs.edit().putString(KEY_LAST_AUTO_SHA, newestSha).apply()
            markChecked(prefs, now)
            return Outcome.None
        }
        if (prefs.getString(KEY_LAST_APPLIED, null) == newest.id) {
            markChecked(prefs, now)
            return Outcome.None
        }
        val failure = try {
            applyFn(newest)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.e(TAG, "auto apply threw ${error.javaClass.simpleName}")
            recordOutcome(prefs, "failed:exception", now)
            markRetryWindow(prefs, now, intervalMs)
            return Outcome.Failed("exception")
        }
        if (failure != null) {
            // R-06/R-07: 事务内 gate 复核失败时按 Skipped 记录，不当成普通失败静默吞掉。
            KeyboxGate.skipForFailureCode(failure)?.let { skip ->
                recordOutcome(prefs, "skipped:${skip.name.lowercase(Locale.ROOT)}", now)
                // 开机早期 root/gate 未就绪时立即留给 rootReady 重试；明确的锁态/欺骗
                // 或未知 gate 走 30 分钟重试窗口，不占满整个检查间隔。
                if (skip != KeyboxGate.Skip.NO_ROOT && skip != KeyboxGate.Skip.GATE_UNKNOWN) {
                    markRetryWindow(prefs, now, intervalMs)
                }
                Log.w(TAG, "auto keybox update skipped at apply: $failure")
                return Outcome.Skipped(skip)
            }
            recordOutcome(prefs, "failed:${failure.take(40)}", now)
            markRetryWindow(prefs, now, intervalMs)
            Log.w(TAG, "auto apply failed at $failure")
            return Outcome.Failed(failure)
        }
        prefs.edit()
            .putString(KEY_LAST_APPLIED, newest.id)
            .putString(KEY_LAST_AUTO_SHA, newestSha)
            .apply()
        // Applying writes the carrier's user-managed marker; keep the explicit
        // preference in sync so subsequent rotations continue automatically.
        if (!manual) onManualApply(context, newest.id)
        recordOutcome(prefs, "applied", now)
        markChecked(prefs, now)
        return Outcome.Applied(newest.id)
    }

    /** 检查成功（含“已是最新/无需自动应用”）：本进程不再重复，下一次按完整间隔。 */
    private fun markChecked(prefs: SharedPreferences, now: Long) {
        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
        checkedThisProcess = true
    }

    /** 失败/被拦/无可选箱：只推迟 [FAILURE_RETRY_MS]，同一进程内到点可重试。 */
    private fun markRetryWindow(prefs: SharedPreferences, now: Long, intervalMs: Long) {
        prefs.edit().putLong(KEY_LAST_CHECK, now - intervalMs + FAILURE_RETRY_MS).apply()
    }

    private fun recordOutcome(prefs: SharedPreferences, outcome: String, atMs: Long) {
        prefs.edit()
            .putString(KEY_LAST_OUTCOME, outcome)
            .putLong(KEY_LAST_OUTCOME_AT, atMs)
            .apply()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun bundledSha(context: Context): String? = runCatching {
        context.assets.open("xec_keybox.xml").use { sha256(it.readBytes()) }
    }.getOrNull()

    /** 把云端最新箱落盘，供诊断/离线查看；不参与运行时选择。 */
    private fun cache(context: Context, prefs: SharedPreferences, candidate: KeyboxPoolRepository.Candidate) {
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
    internal const val FAILURE_RETRY_MS = 30L * 60L * 1000L
}

/**
 * 自动换箱的候选选择（纯函数，供单测固定语义）。
 *
 * 与引擎 `keybox-feed.sh` 一致：Google RKP（硬件链）优先于旧的 Google RSA 根；
 * 同根类型再比到期时间，避免自动更新把 RKP 降级成旧根；候选必须当前有效且剩余
 * 时间不少于 [KeyboxAutoUpdater.MIN_VALID_MS]。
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
