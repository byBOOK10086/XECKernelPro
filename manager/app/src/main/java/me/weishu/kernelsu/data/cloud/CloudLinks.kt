package me.weishu.kernelsu.data.cloud

/**
 * 云端入口（国内 OpenList，http 即可，无需走 GitHub）。
 *
 * 两个链接都不需要重新发版就能改内容：
 *  - [ANNOUNCEMENT_URL]：主页公告 JSON。管理员改这个文件，App 下次启动就弹新公告。
 *  - [YURIKEY_URL] / [MERGED_KEYBOX_URL]：最新 Yurikey 密钥箱。App 启动后会静默
 *    拉取、校验并缓存；用户已经在密钥池里应用过云端箱子时，还会自动换到更新的
 *    有效箱子（见 KeyboxAutoUpdater）。
 *
 * 服务器路径对应 OpenList 的 /d/ 公开下载目录；上传脚本见
 * `_scratch/keybox_mirror.py`（密钥箱）和 `_scratch/announcement_upload.py`。
 */
object CloudLinks {
    /** 主页公告（JSON，见 CloudAnnouncementRepository 里的字段说明）。 */
    const val ANNOUNCEMENT_URL = "http://42.193.123.248:5244/d/announce/announcement.json"

    /** 上游 Yurikey 原箱（镜像保持字节一致，用于自动检测上游新一代）。 */
    const val YURIKEY_URL = "http://42.193.123.248:5244/d/keybox/yurikey"

    /** 迅雷云盘镜像（分享目录，提取码固定）。APK 与内核包都会同步上传。 */
    const val XUNLEI_URL = "https://pan.xunlei.com/s/VP9XRrM5aM-E-0NTjNnhuVB2A1"
    const val XUNLEI_CODE = "jcjk"

    /** 合并池：当期箱子 + 长期回退箱，运行时优先用它。 */
    const val MERGED_KEYBOX_URL = "http://42.193.123.248:5244/d/keybox/xec"

    /**
     * 密钥箱候选地址，按顺序尝试；第一个通过本地校验的地址即作为清单来源。
     *
     * 这两个是部署在 42.193.123.248:5244 的第一方镜像（只有明文 http）。[KeyboxFeedPolicy]
     * 对 `TRUSTED_HTTP_ENDPOINTS` 里的 host:port 单独放行（R-09 的其余 http 仍拒绝）；
     * 下载后的箱子照旧过链/根/有效期/吊销校验。云端签发改走 https 时替换这里即可。
     */
    val KEYBOX_URLS = listOf(MERGED_KEYBOX_URL, YURIKEY_URL)
}
