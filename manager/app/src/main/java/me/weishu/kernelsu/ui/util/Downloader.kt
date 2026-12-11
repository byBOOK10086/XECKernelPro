package me.weishu.kernelsu.ui.util

import android.content.Context
import android.net.Uri
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import me.weishu.kernelsu.ksuApp
import me.weishu.kernelsu.ui.util.module.LatestVersionInfo
import okhttp3.Request

/**
 * 计算一个（已经下载到本地的）文件的 sha256，小写十六进制。
 *
 * 模块仓库的索引里带 zip 的 sha256；下载完成后校验一次，中转/CDN 被替换或传输被截断都能当场发现，
 * 而不是把一个来路不明的 zip 交给安装器。读不到文件返回 null（调用方按"无法判定"处理）。
 */
fun sha256Of(context: Context, uri: Uri): String? = runCatching {
    val digest = MessageDigest.getInstance("SHA-256")
    context.contentResolver.openInputStream(uri)?.use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
        }
    } ?: return@runCatching null
    digest.digest().joinToString("") { "%02x".format(it) }
}.getOrNull()

/** 同上，但直接对一个本地文件算（主题包、下载到私有目录的产物）。 */
fun sha256Of(file: File): String? = runCatching {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
        }
    }
    digest.digest().joinToString("") { "%02x".format(it) }
}.getOrNull()

/**
 * @author weishu
 * @date 2023/6/22.
 */
suspend fun download(
    url: String,
    fileName: String,
    onDownloaded: (Uri) -> Unit = {},
    onDownloading: () -> Unit = {},
    onProgress: (Int) -> Unit = {}
) {
    onDownloading()

    val downloadId = DownloadManager.enqueue(
        context = ksuApp,
        url = url,
        fileName = fileName,
        onCompleted = onDownloaded,
    )

    DownloadManager.downloads
        .onEach { map -> map[downloadId]?.let { onProgress(it.progress) } }
        .first { map ->
            val status = map[downloadId]?.status
            status == DownloadManager.Status.COMPLETED ||
                status == DownloadManager.Status.FAILED
        }
}

/** APK 资产名末尾的版本号；改名的旧包（`.apk.bak`）因此不会被当成可下载版本。 */
private val APK_VERSION = Regex("_(\\d+)(?:-release|-debug)?\\.apk$")

fun checkNewVersion(): LatestVersionInfo {
    if (!isNetworkAvailable(ksuApp)) return LatestVersionInfo()
    return checkNewVersionFromGithub()
}

private fun checkNewVersionFromGithub(): LatestVersionInfo {
    // 拉取全部 release，用于累计下载量与最新版本信息。
    //
    // 列表顺序**不能**当作"最新在前"：2026-12-06 发 v31460 时它落在第 18 位，
    // 前面仍是 v31459；v31457→v31458 也踩过同一次坑。所以顺序只用来累计下载量，
    // 版本判定改成"所有非草稿 release 里取 versionCode 最大的那份"。
    val url = "https://api.github.com/repos/byBOOK10086/XECKernelPro/releases?per_page=100"
    // default null value if failed
    val defaultValue = LatestVersionInfo()
    runCatching {
        ksuApp.okhttpClient.newCall(Request.Builder().url(url).build()).execute()
            .use { response ->
                if (!response.isSuccessful) {
                    return defaultValue
                }
                return pickLatestApk(org.json.JSONArray(response.body.string()))
            }
    }
    return defaultValue
}

/**
 * 纯函数：从 GitHub `/releases` 的原始 JSON 里挑出**版本号最大**的非草稿包。
 *
 * 抽出来是为了能单测。列表顺序在这里完全没有语义——2026-12-06 发 v31460 时它落在
 * 第 18 位、前面还是 v31459；v31457→v31458 也踩过同一次坑——所以顺序只用来累计
 * 下载量，版本判定只比 APK 文件名末尾的 versionCode。
 */
internal fun pickLatestApk(releases: org.json.JSONArray): LatestVersionInfo {
    var totalDownloads = 0L
    var versionCode = 0
    var downloadUrl = ""
    var changelog = ""

    for (i in 0 until releases.length()) {
        val release = releases.getJSONObject(i)
        // 草稿不是"新版本"：草稿的 asset 对普通用户是 404。2026-11-09 实测本仓库前五条
        // 正是 11-05 留下的草稿（v31355…v31350），旧逻辑会取第一条，于是站点源一旦不可用，
        // 管理器就会提示一个点开必然 404 的版本。下载量照旧统计，只跳过版本判定。
        val isDraft = release.optBoolean("draft")
        val assets = release.optJSONArray("assets") ?: continue

        for (j in 0 until assets.length()) {
            totalDownloads += assets.getJSONObject(j).optLong("download_count")
        }
        if (isDraft) continue

        // 兼容 XECKernel Ultra_<versionName>_<versionCode>-release.apk 以及上游
        // KernelSU_v<ver>_<versionCode>-release.apk 等命名，只取文件名末尾的版本号。
        for (j in 0 until assets.length()) {
            val asset = assets.getJSONObject(j)
            val matchResult = APK_VERSION.find(asset.getString("name")) ?: continue
            val code = matchResult.groupValues[1].toIntOrNull() ?: continue
            if (code <= versionCode) continue
            versionCode = code
            downloadUrl = asset.getString("browser_download_url")
            changelog = release.optString("body")
        }
    }

    return LatestVersionInfo(
        versionCode,
        downloadUrl,
        changelog,
        totalDownloads
    )
}
