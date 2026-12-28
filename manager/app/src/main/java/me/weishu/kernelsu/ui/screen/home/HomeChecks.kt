package me.weishu.kernelsu.ui.screen.home

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.ui.util.module.LatestVersionInfo

/** Reject duplicates (even identical ones), partial records and failed commands. */
internal fun daemonStatus(success: Boolean, lines: List<String>): DaemonProbeStatus {
    if (!success) return DaemonProbeStatus.UNKNOWN
    val record = lines.singleOrNull { it.trimStart().startsWith("XDAEMON") }
    return when (record) {
        "XDAEMON=1" -> DaemonProbeStatus.PRESENT
        "XDAEMON=0" -> DaemonProbeStatus.MISSING
        else -> DaemonProbeStatus.UNKNOWN
    }
}

enum class HomeProof { UNKNOWN, NOT_RUN, UNVERIFIED, VERIFIED }

internal fun homeProof(routed: Boolean, hasResult: Boolean, verified: Boolean): HomeProof = when {
    !routed -> HomeProof.NOT_RUN
    !hasResult -> HomeProof.UNKNOWN
    verified -> HomeProof.VERIFIED
    else -> HomeProof.UNVERIFIED
}

/** A normal refresh respects the preference, including while queued for IO. */
internal class HomeVersionChecks(
    private val enabled: () -> Boolean,
    private val fetch: (Boolean) -> LatestVersionInfo,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun run(explicit: Boolean): LatestVersionInfo? {
        if (!explicit && !enabled()) return null
        val info = withContext(dispatcher) {
            if (explicit || enabled()) fetch(explicit) else null
        }
        return info?.takeIf { explicit || enabled() }
    }
}

internal fun updateConfirmation(
    info: LatestVersionInfo,
    missing: String,
    formatDigest: (String) -> String,
): String {
    val digest = me.weishu.kernelsu.ui.util.normalizeSha256(info.sha256)?.let(formatDigest) ?: missing
    return listOf(info.changelog.trim(), digest).filter { it.isNotBlank() }.joinToString("\n\n")
}
