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

    /** 合并池：当期箱子 + 长期回退箱，运行时优先用它。 */
    const val MERGED_KEYBOX_URL = "http://42.193.123.248:5244/d/keybox/xec"

    /**
     * 密钥箱候选地址，按顺序尝试；第一个通过本地校验的地址即作为清单来源。
     *
     * R-09：目前这些仍是明文 `http://` 镜像地址，管理器的 [KeyboxFeedPolicy] 会全部
     * 拒绝并给出“需要 HTTPS”的 Skipped 状态（不会发起请求，也不会自动写箱子）。
     * 镜像提供 `https://` 后把这个列表替换成 HTTPS 地址即可自动恢复云端签发/自动更新；
     * 内置与本地 keybox 的列出/应用不受影响。
     */
    val KEYBOX_URLS = listOf(MERGED_KEYBOX_URL, YURIKEY_URL)
}
