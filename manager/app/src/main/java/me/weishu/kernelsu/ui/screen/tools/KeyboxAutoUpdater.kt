package me.weishu.kernelsu.ui.screen.tools

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 自动下拉最新 Yurikey：App 启动后按 6 小时一次的节奏从
 * [me.weishu.kernelsu.data.cloud.CloudLinks.KEYBOX_URLS] 拉取云端密钥箱，
 * 用和密钥池完全相同的本地校验（XML 结构、私钥配对、证书链、有效期）过滤，
 * 把最新有效箱缓存到 filesDir/cloud_keybox/latest.xml。
 *
 * 只有在用户**已经手动应用过**密钥池里的箱子之后，才允许静默换新：
 * 这样既不会覆盖用户自己的自定义 keybox，又能在上游轮换后自动保持最新。
 * 首次应用通过 KeyboxPoolDialog 触发，并调用 [onManualApply] 记住状态。
 */
internal object KeyboxAutoUpdater {
    private const val PREFS = "cloud_keybox_auto"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val KEY_LAST_APPLIED = "last_applied_id"
    private const val KEY_USER_MANAGED = "user_managed"
    private const val KEY_CACHED_ID = "cached_id"
    private const val KEY_CACHED_EXPIRES = "cached_expires"
    private const val CACHE_DIR = "cloud_keybox"
    private const val CACHE_FILE = "latest.xml"
    private const val CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000
    private const val MIN_VALID_MS = 3L * 24 * 60 * 60 * 1000

    @Volatile
    private var checkedThisProcess = false

    /** 用户在密钥池里手动应用了一份云端箱子；从此允许自动跟随更新。 */
    fun onManualApply(context: Context, id: String) {
        prefs(context).edit()
            .putBoolean(KEY_USER_MANAGED, true)
            .putString(KEY_LAST_APPLIED, id)
            .apply()
    }

    /**
     * 返回本次自动应用的箱子 id；没有拉取/没有更新的可用箱/未获授权时返回 null。
     * 全程静默，任何异常都不冒泡到首页。
     */
    suspend fun maybeUpdate(context: Context): String? = withContext(Dispatchers.IO) {
        if (checkedThisProcess) return@withContext null
        checkedThisProcess = true
        val prefs = prefs(context)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_LAST_CHECK, 0L) < CHECK_INTERVAL_MS) return@withContext null

        val candidates = runCatching { KeyboxPoolRepository.fetchCloudCandidates() }
            .getOrDefault(emptyList())
        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
        val newest = candidates
            .filter { it.isCurrent(now) && it.expiresAt - now >= MIN_VALID_MS }
            .maxByOrNull { it.expiresAt } ?: return@withContext null
        runCatching { cache(context, prefs, newest) }

        if (!prefs.getBoolean(KEY_USER_MANAGED, false)) return@withContext null
        if (prefs.getString(KEY_LAST_APPLIED, null) == newest.id) return@withContext null
        val applied = runCatching { KeyboxPoolRepository.apply(context, newest) }.getOrDefault(false)
        if (!applied) return@withContext null
        prefs.edit().putString(KEY_LAST_APPLIED, newest.id).apply()
        newest.id
    }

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
}
