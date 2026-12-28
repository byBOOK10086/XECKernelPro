package me.weishu.kernelsu.data.cloud

import me.weishu.kernelsu.BuildConfig

/**
 * 第一方云端入口。所有地址都由同一个 HTTPS 存储源派生，默认不内置明文回退。
 *
 * 两个链接都不需要重新发版就能改内容：
 *  - [ANNOUNCEMENT_URL]：主页公告 JSON。管理员改这个文件，App 下次启动就弹新公告。
 *  - [YURIKEY_URL] / [MERGED_KEYBOX_URL]：最新 Yurikey 密钥箱。App 启动后会静默
 *    拉取、校验并缓存；用户已经在密钥池里应用过云端箱子时，还会自动换到更新的
 *    有效箱子（见 KeyboxAutoUpdater）。
 *
 * 存储路径对应公开下载目录的 `/d/`。`XEC_UPDATE_BASE` 为空时这些入口为空，调用方必须
 * 失败关闭，继续使用内置/本机资源或 GitHub 安全兜底。
 */
object CloudLinks {
    private val storageOrigin: String
        get() = BuildConfig.XEC_UPDATE_BASE.trimEnd('/')

    private fun storageUrl(path: String): String =
        storageOrigin.takeIf { it.isNotEmpty() }?.let { "$it/$path" }.orEmpty()

    /** 主页公告（JSON，见 CloudAnnouncementRepository 里的字段说明）。 */
    val ANNOUNCEMENT_URL: String
        get() = storageUrl("d/announce/announcement.json")

    /** 上游 Yurikey 原箱（镜像保持字节一致，用于自动检测上游新一代）。 */
    val YURIKEY_URL: String
        get() = storageUrl("d/keybox/yurikey")

    /** 迅雷云盘镜像（分享目录，提取码固定）。APK 与内核包都会同步上传。 */
    const val XUNLEI_URL = "https://pan.xunlei.com/s/VP9XRrM5aM-E-0NTjNnhuVB2A1"
    const val XUNLEI_CODE = "jcjk"

    /** 合并池：当期箱子 + 长期回退箱，运行时优先用它。 */
    val MERGED_KEYBOX_URL: String
        get() = storageUrl("d/keybox/xec")

    /**
     * 密钥箱候选地址，按顺序尝试；第一个通过本地校验的地址即作为清单来源。
     *
     * Only a provisioned HTTPS storage origin may contribute feed candidates.
     */
    val KEYBOX_URLS: List<String>
        get() = listOf(MERGED_KEYBOX_URL, YURIKEY_URL).filter { it.isNotEmpty() }
}
