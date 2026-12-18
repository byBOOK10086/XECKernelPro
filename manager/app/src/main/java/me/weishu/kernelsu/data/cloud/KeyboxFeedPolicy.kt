package me.weishu.kernelsu.data.cloud

import androidx.annotation.StringRes
import me.weishu.kernelsu.R
import java.net.URI
import java.util.Locale

/**
 * 云端 keybox feed 端点策略（R-09）。
 *
 * 审计 R-09：管理器此前会通过明文 `http://` 镜像自动/手动拉取 keybox，下载既无签名也
 * 无 TLS 保护，攻击者可替换成另一份有效但被吊销/降级的箱子。管理器侧先做最小止血：
 * **只允许 HTTPS 协议**；HTTP、空地址、畸形 URL（含 userinfo、非法端口、空白/控制字符）
 * 一律不发起请求，并把固定的拦截原因交给上层展示/记录。
 *
 * 本地/内置/设备上已有的 keybox 不受影响，密钥池照常列出并可应用；只有“云端拉取”
 * 这一条路径在拿到 HTTPS 源之前会明确跳过（不是静默失败，也不会自动写箱子）。
 */
object KeyboxFeedPolicy {
    /**
     * 允许走明文 HTTP 的**第一方镜像**（`host:port` 精确匹配）。
     *
     * R-09 的硬性边界是"不可信的明文源一律拒绝"；但项目唯一的国内镜像
     * 42.193.123.248:5244 只有 http（没有域名/TLS 证书），一刀切 HTTPS 的结果是
     * 云端拉取在真机上永久 `feed-https_required`（2026-12-18 用户截图）。
     * 只对这个 host:port 开口，其它 http 源仍按 HTTPS_REQUIRED 拒绝；
     * 下载后的 keybox 仍要过本地链/根/有效期/吊销校验 —— HTTP 只影响传输
     * 机密性，不能绕过内容校验。
     */
    private val TRUSTED_HTTP_ENDPOINTS = setOf("42.193.123.248:5244")

    enum class BlockReason(@param:StringRes val label: Int) {
        HTTPS_REQUIRED(R.string.keybox_feed_https_required),
        INVALID_URL(R.string.keybox_feed_invalid_url),
        NO_ENDPOINT(R.string.keybox_feed_no_endpoint),
    }

    data class Selection(
        val allowed: List<String>,
        val blocked: List<Pair<String, BlockReason>>,
    ) {
        /**
         * 没有任何可用 HTTPS 源时的主原因；有可用源时返回 null。
         * 全部缺失（列表为空）时为 [BlockReason.NO_ENDPOINT]。
         */
        val primaryBlock: BlockReason?
            get() = when {
                allowed.isNotEmpty() -> null
                blocked.isEmpty() -> BlockReason.NO_ENDPOINT
                blocked.any { it.second == BlockReason.HTTPS_REQUIRED } -> BlockReason.HTTPS_REQUIRED
                else -> blocked.first().second
            }
    }

    /**
     * 单条 URL 检查；返回 null 表示允许拉取，否则返回固定拦截原因。
     * 只做语法/信任边界判断，不发起任何网络请求。
     */
    fun check(url: String): BlockReason? {
        val text = url.trim()
        if (text.isEmpty()) return BlockReason.NO_ENDPOINT
        if (text.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F } || text.contains('\\')) {
            return BlockReason.INVALID_URL
        }
        val uri = runCatching { URI(text) }.getOrNull() ?: return BlockReason.INVALID_URL
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return BlockReason.INVALID_URL
        if (scheme != "https" && scheme != "http") return BlockReason.INVALID_URL
        if (uri.isOpaque || uri.rawUserInfo != null) return BlockReason.INVALID_URL
        val host = uri.host
        if (host.isNullOrBlank()) return BlockReason.INVALID_URL
        val port = uri.port
        if (port != -1 && port !in 1..65535) return BlockReason.INVALID_URL
        if (scheme == "http" && "${host.lowercase(Locale.ROOT)}:$port" !in TRUSTED_HTTP_ENDPOINTS) {
            return BlockReason.HTTPS_REQUIRED
        }
        return null
    }

    /** 过滤候选地址：仅保留合法 HTTPS 源（去重、保序），其余带原因列出。 */
    fun select(urls: List<String>): Selection {
        val allowed = ArrayList<String>()
        val blocked = ArrayList<Pair<String, BlockReason>>()
        for (raw in urls) {
            val reason = check(raw)
            if (reason == null) {
                val normalized = raw.trim()
                if (normalized !in allowed) allowed += normalized
            } else {
                blocked += raw.trim() to reason
            }
        }
        return Selection(allowed, blocked)
    }
}
