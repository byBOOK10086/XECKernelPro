package me.weishu.kernelsu.data.network

import java.net.URI
import java.util.Locale

/**
 * Validation for user-configured catalogue and index endpoints.
 *
 * These URLs are supplied by the user and persisted between launches, so validation must be
 * repeated when they are read as well as when they are entered. Queries are preserved because
 * the theme index uses a cache-busting query parameter.
 */
object HttpsUrlPolicy {
    /**
     * Returns [value] trimmed when it is an absolute HTTPS URL suitable for an OkHttp request.
     * Credentials, fragments, control characters, whitespace and backslashes are rejected.
     */
    fun normalize(value: String): String? {
        val text = value.trim()
        if (text.isEmpty()) return null
        if (text.any { it.isWhitespace() || it.isISOControl() } || text.contains('\\')) return null

        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        if (uri.isOpaque || uri.rawUserInfo != null || uri.rawFragment != null) return null
        if (uri.scheme?.lowercase(Locale.ROOT) != "https") return null
        if (uri.host.isNullOrBlank()) return null
        val port = uri.port
        if (port != -1 && port !in 1..65535) return null
        return text
    }
}
