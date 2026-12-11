package me.weishu.kernelsu.data.cloud

import me.weishu.kernelsu.BuildConfig

/**
 * 云端入口。公告地址由构建环境提供。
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
    val ANNOUNCEMENT_URL: String? = BuildConfig.XEC_ANNOUNCEMENT_URL.ifEmpty { null }

    /** 上游 Yurikey 原箱（镜像保持字节一致，用于自动检测上游新一代）。 */
    const val YURIKEY_URL = "http://42.193.123.248:5244/d/keybox/yurikey"

    /** 合并池：当期箱子 + 长期回退箱，运行时优先用它。 */
    const val MERGED_KEYBOX_URL = "http://42.193.123.248:5244/d/keybox/xec"

    /** 密钥箱候选地址，按顺序尝试；第一个通过本地校验的地址即作为清单来源。 */
    val KEYBOX_URLS = listOf(MERGED_KEYBOX_URL, YURIKEY_URL)
}
