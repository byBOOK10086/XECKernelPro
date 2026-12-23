package me.weishu.kernelsu.ui.util.module

data class LatestVersionInfo(
    val versionCode: Int = 0,
    val downloadUrl: String = "",
    val changelog: String = "",
    val downloadCount: Long = 0,
    /** 发布方给出的 APK SHA-256（小写 64 位十六进制）；空串 = 源未提供。 */
    val sha256: String = "",
    /** 迅雷云盘备用下载地址（分享页）；空串 = 不展示该入口。 */
    val xunleiUrl: String = "",
    /** 迅雷分享提取码。 */
    val xunleiCode: String = "",
)
