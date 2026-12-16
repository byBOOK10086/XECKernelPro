package me.weishu.kernelsu.ui.screen.remote

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException

/**
 * 未签名远程模块的落盘位置（审计 S-05）。
 *
 * 未签名/签名不符的链接不再自动 root 刷入，只把已校验 SHA-256 的 zip 保存到
 * 公共 `Download/XECKernelRemote/`，由用户在模块页自行选择安装；保存失败则删除
 * 临时文件并拒绝继续。
 */
internal object RemoteDownloadStore {
    private const val SUBDIR = "XECKernelRemote"

    fun save(context: Context, source: File, name: String): String? = runCatching {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + SUBDIR)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("cannot create Downloads entry")
        try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("cannot open Downloads output")
            output.use { out -> source.inputStream().use { it.copyTo(out) } }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "${Environment.DIRECTORY_DOWNLOADS}/$SUBDIR/$name"
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }.getOrNull()
}
