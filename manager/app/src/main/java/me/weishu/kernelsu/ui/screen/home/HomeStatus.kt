package me.weishu.kernelsu.ui.screen.home

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.component.dialog.rememberConfirmDialog
import me.weishu.kernelsu.ui.util.module.LatestVersionInfo
import me.weishu.kernelsu.ui.util.normalizeSha256
import me.weishu.kernelsu.ui.util.safeUpdateUrl
import java.text.DateFormat
import java.util.Date

@Composable
internal fun HomeUpdateButton(state: HomeUiState, actions: HomeActions, tint: Color) {
    IconButton(onClick = actions.onCheckUpdates, enabled = !state.checkingUpdates) {
        Icon(
            Icons.Rounded.SystemUpdate,
            contentDescription = stringResource(
                if (state.checkingUpdates) R.string.home_checking else R.string.home_check_now,
            ),
            tint = if (state.checkingUpdates) tint.copy(alpha = 0.5f) else tint,
        )
    }
}

@Composable
internal fun proofSummary(state: HomeUiState): String {
    val label = stringResource(
        when (state.teeProof) {
            HomeProof.NOT_RUN -> R.string.home_proof_not_run
            HomeProof.VERIFIED -> R.string.home_proof_verified
            HomeProof.UNVERIFIED -> R.string.home_proof_unverified
            HomeProof.UNKNOWN -> R.string.home_proof_unknown
        },
    )
    val formatter = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
    return listOfNotNull(
        state.teeSampledAtMs?.let { stringResource(R.string.tee_sampled_at, formatter.format(Date(it))) },
        stringResource(R.string.home_proof_state, label),
        state.proofSampledAtMs?.let { stringResource(R.string.home_proof_time, formatter.format(Date(it))) },
    ).joinToString("\n")
}

/** Bind the displayed digest and the confirmed destination to the same immutable result. */
@Composable
internal fun rememberUpdatePrompt(info: LatestVersionInfo, actions: HomeActions): (Boolean) -> Unit {
    val resources = LocalResources.current
    val title = stringResource(R.string.new_version_available, info.versionCode.toString())
    val body = updateConfirmation(info, stringResource(R.string.home_update_sha256_missing)) {
        resources.getString(R.string.home_update_sha256, it)
    }
    val external = stringResource(R.string.home_update_external)
    val open = stringResource(R.string.home_update_open)
    var pending by remember { mutableStateOf<String?>(null) }
    val dialog = rememberConfirmDialog(
        onConfirm = {
            val target = pending
            pending = null
            target?.let(actions.onOpenUrl)
        },
        onDismiss = { pending = null },
    )
    return { mirror ->
        val requested = if (mirror) info.xunleiUrl else info.downloadUrl
        val safe = safeUpdateUrl(requested)
            ?.takeIf { normalizeSha256(info.sha256) != null }
        val target = safe ?: "https://github.com/byBOOK10086/XECKernelPro/releases"
        pending = target
        dialog.showConfirm(
            title = title,
            content = "$body\n\n$external\n$target",
            markdown = false,
            confirm = open,
        )
    }
}
