package me.weishu.kernelsu.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.util.getRootShell
import me.weishu.kernelsu.ui.util.readPreinitBootStatus

@Composable
internal fun preinitBootStatusText(show: Boolean): String? {
    val status by produceState<String?>(null, show) {
        value = null
        if (show) {
            value = withContext(Dispatchers.IO) {
                runCatching { readPreinitBootStatus(getRootShell()) }.getOrNull() ?: "unknown"
            }
        }
    }
    return when (status) {
        null -> null
        "entered" -> stringResource(R.string.preinit_boot_entered)
        "handed_off" -> stringResource(R.string.preinit_boot_handed_off)
        "skipped" -> stringResource(R.string.preinit_boot_skipped)
        "handoff_failed" -> stringResource(R.string.preinit_boot_failed)
        else -> stringResource(R.string.preinit_boot_unknown)
    }
}
