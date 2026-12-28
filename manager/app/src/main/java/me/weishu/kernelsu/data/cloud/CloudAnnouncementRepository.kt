package me.weishu.kernelsu.data.cloud

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.BuildConfig
import me.weishu.kernelsu.ksuApp
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * 主页公告：启动时拉取一次 [CloudLinks.ANNOUNCEMENT_URL]，同一条公告只弹一次。
 *
 * JSON 字段（全部 UTF-8 文本）：
 * ```json
 * {
 *   "id": "2026-12-05-example",      // 必填；改 id 才会再次弹窗
 *   "title": "公告标题",              // 可选，缺省用 "公告"
 *   "message": "正文，支持 \n 换行",   // 必填
 *   "title_en": "Title",             // 可选；英文系统优先用这两个字段
 *   "message_en": "Body",
 *   "url": "https://...",            // 可选；非空时显示"查看详情"
 *   "min_version_code": 31450,       // 可选；只在 >= 该 versionCode 的 App 上显示
 *   "max_version_code": 0,           // 可选；0/缺省表示不限制
 *   "enabled": true                  // 可选；false 等于临时撤下公告
 * }
 * ```
 *
 * 网络/解析失败一律静默返回 null：公告不能影响首页加载。正文只做纯文本展示，
 * 不渲染 HTML/Markdown，也不执行任何脚本。
 */
internal object CloudAnnouncementRepository {
    private const val PREFS = "cloud_announcement"
    private const val KEY_LAST_SEEN = "last_seen_id"
    private const val MAX_BODY_BYTES = 64 * 1024
    private const val MAX_TITLE = 200
    private const val MAX_MESSAGE = 4_000
    private const val MAX_URL = 2_048

    data class Announcement(
        val id: String,
        val title: String,
        val message: String,
        val url: String?,
    )

    @Volatile
    private var checkedThisProcess = false

    /** 本进程内只拉一次；返回未读公告，已读/无公告/失败返回 null。 */
    suspend fun fetchPending(): Announcement? = withContext(Dispatchers.IO) {
        if (checkedThisProcess) return@withContext null
        checkedThisProcess = true
        val announcement = runCatching { fetchAndParse() }.getOrNull() ?: return@withContext null
        val prefs = ksuApp.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastSeen = prefs.getString(KEY_LAST_SEEN, null)
        announcement.takeIf { it.id != lastSeen }
    }

    /** 记为已读；下次换 id 才会再弹。 */
    fun markSeen(id: String) {
        ksuApp.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LAST_SEEN, id)
            .apply()
    }

    private fun fetchAndParse(): Announcement? {
        if (CloudLinks.ANNOUNCEMENT_URL.isEmpty()) return null
        val request = Request.Builder()
            .url(CloudLinks.ANNOUNCEMENT_URL)
            .header("Cache-Control", "no-cache")
            .get()
            .build()
        ksuApp.okhttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body
            if (body.contentLength() > MAX_BODY_BYTES) return null
            val bytes = readLimited(body.byteStream())
            val json = runCatching { JSONObject(bytes.toString(Charsets.UTF_8)) }.getOrNull() ?: return null
            return parse(json)
        }
    }

    private fun parse(json: JSONObject): Announcement? {
        if (json.has("enabled") && !json.optBoolean("enabled", true)) return null
        val id = json.optString("id").trim()
        if (id.isEmpty() || id.length > 128) return null
        val versionCode = BuildConfig.VERSION_CODE
        val minVersion = json.optInt("min_version_code", 0)
        val maxVersion = json.optInt("max_version_code", 0)
        if (minVersion > 0 && versionCode < minVersion) return null
        if (maxVersion > 0 && versionCode > maxVersion) return null

        val english = Locale.getDefault().language.equals("en", ignoreCase = true)
        val title = pick(json, if (english) "title_en" else "title", "title")
        val message = pick(json, if (english) "message_en" else "message", "message")
        if (message.isBlank()) return null
        val rawUrl = json.optString("url").trim()
        val parsedUrl = rawUrl.takeIf { it.length in 1..MAX_URL }?.toHttpUrlOrNull()
        val url = parsedUrl?.takeIf {
            it.isHttps &&
                it.username.isEmpty() &&
                it.password.isEmpty() &&
                it.fragment == null
        }?.toString()
        return Announcement(
            id = id,
            title = title.take(MAX_TITLE),
            message = message.take(MAX_MESSAGE),
            url = url,
        )
    }

    private fun pick(json: JSONObject, preferred: String, fallback: String): String {
        val preferredValue = json.optString(preferred).trim()
        if (preferredValue.isNotEmpty()) return preferredValue
        return json.optString(fallback).trim()
    }

    private fun readLimited(input: java.io.InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            check(out.size() + read <= MAX_BODY_BYTES) { "announcement too large" }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }
}
