package me.weishu.kernelsu.ui.screen.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.component.dialog.XDialog
import me.weishu.kernelsu.ui.component.dialog.XDialogTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton

/**
 * TEE 诊断与修复面板（S-04）：把此前不可达的 TeeDiagnostics / TeeAttestation /
 * RkpRepair 接到设置页。展示引擎进程、keystore2 注入、keybox 校验（根/吊销/天数）、
 * OMK 实际文件与 carrier 副本的一致性（R-04）、检测器路由与 boot 属性；修复与 RKP
 * 重签失败会明确显示原因，不再静默。
 *
 * R-16：弹窗从 Material3 `AlertDialog` 迁到项目统一的 `XDialog`（根层玻璃浮层 +
 * Miuix `Text`/`TextButton`），与密钥池、SELinux 守卫等弹窗同一套主题；Suki 层的
 * 纯色 `SukiDialog` 只用于 Suki 专属组件，本弹窗由两层共用，走主题中立的 XDialog。
 */
@Composable
fun TeeDiagnosticsDialog(
    uiState: SettingsUiState,
    actions: SettingsScreenActions,
) {
    if (!uiState.teeDiagnosticsOpen) return
    val repairing = uiState.teeRepairBusy || uiState.teeVendorRepairBusy ||
        uiState.teeDiagnosticsBusy || uiState.teeAttestationBusy
    XDialog(
        show = true,
        onDismissRequest = { if (!repairing) actions.onCloseTeeDiagnostics() },
    ) {
        XDialogTitle(text = stringResource(R.string.settings_tee_diag_title))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 480.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (uiState.teeDiagnosticsBusy) {
                Text(stringResource(R.string.settings_tee_diag_busy))
            }
            val reading = uiState.reading
            val snapshot = reading.sample
            val format = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.MEDIUM)
            if (reading.failed || (!reading.current && snapshot != null)) {
                val label = when {
                    !reading.failed -> R.string.tee_previous_sample
                    snapshot == null -> R.string.tee_refresh_failed
                    else -> R.string.tee_refresh_stale
                }
                Text(stringResource(label))
            }
            snapshot?.let {
                Text(stringResource(R.string.tee_sampled_at, format.format(java.util.Date(it.sampledAtMs))))
            }
            if (snapshot == null) {
                if (!uiState.teeDiagnosticsBusy && !reading.failed) {
                    Text(stringResource(R.string.settings_tee_diag_none))
                }
            } else {
                val keybox = snapshot.keybox
                val lines = buildList {
                    add("engine_enabled=${snapshot.engineEnabled}")
                    add("engine_dir=${snapshot.engineDir ?: "-"}")
                    add("keymint_pid=${snapshot.enginePid}")
                    add("keystore2_injected=${snapshot.engineInjected?.toString() ?: "unknown"}")
                    val keyboxBits = buildString {
                        append("keybox_present=${snapshot.keyboxPresent}")
                        append(" keybox_ok=${keybox?.ok ?: "unknown"}")
                        keybox?.deviceId?.let { append(" device=$it") }
                        keybox?.rootType?.let { append(" root=$it") }
                        snapshot.keyboxDaysLeft?.let { append(" days_left=$it") }
                    }
                    add(keyboxBits)
                    keybox?.revocation?.let { add("keybox_revocation=$it") }
                    keybox?.errors?.takeIf { it.isNotEmpty() }?.let {
                        add("keybox_errors=${it.joinToString("; ").take(240)}")
                    }
                    // R-04：live / carrier OMK / OMK 真源三者不一致时，检测工具拿到的
                    // 仍是旧箱；这里把状态与截断哈希直接摆出来，便于定位“双真源裂脑”。
                    add(
                        buildString {
                            append("omk_present=${snapshot.omkPresent}")
                            append(" carrier_omk_present=${snapshot.carrierOmkPresent}")
                            append(" omk_consistent=${snapshot.omkConsistent?.toString() ?: "unknown"}")
                            snapshot.omkCheckMethod?.let { append(" check=$it") }
                        },
                    )
                    snapshot.liveSha?.let { add("live_sha=${it.take(12)}") }
                    snapshot.carrierOmkSha?.let { add("carrier_omk_sha=${it.take(12)}") }
                    snapshot.omkSha?.let { add("omk_sha=${it.take(12)}") }
                    add("detector_route=${snapshot.detectorRoute ?: "-"}")
                    add(
                        "target_count=${snapshot.targetCount} " +
                            "verifier_in_target=${snapshot.targetHasVerifier}",
                    )
                    add(
                        "boot_props=${snapshot.bootStateProp ?: "-"}/" +
                            "${snapshot.flashLockedProp ?: "-"}/" +
                            "${snapshot.deviceStateProp ?: "-"}",
                    )
                    add("rkp_tool=${snapshot.realRepairTool ?: "-"}")
                    // L-3：把 90s 证明缓存年龄暴露到诊断输出；"重新探测"会先清缓存再 probe(fresh)。
                    if (snapshot.errors.isNotEmpty()) {
                        add("errors=${snapshot.errors.joinToString("; ").take(240)}")
                    }
                    if (snapshot.logLines.isNotEmpty()) {
                        add("log=${snapshot.logLines.joinToString(" | ").take(300)}")
                    }
                }
                lines.forEach { line ->
                    Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            }

            if (uiState.teeRepairBusy) {
                Text(stringResource(R.string.settings_tee_diag_busy))
            }
            if (uiState.teeRepairSteps.isNotEmpty()) {
                Text(stringResource(R.string.settings_tee_diag_repair), fontSize = 12.sp)
                uiState.teeRepairSteps.forEach { step ->
                    Text(
                        "${if (step.ok) "✓" else "✗"} ${step.label}: ${step.detail}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                    )
                }
            }
            uiState.teeRepairMessage?.let {
                Text(stringResource(R.string.settings_tee_diag_repair_failed, it), fontSize = 12.sp)
            }
            if (uiState.teeAttestationBusy) {
                Text(stringResource(R.string.settings_tee_diag_busy))
            }
            reading.proofAtMs?.let {
                Text(stringResource(R.string.home_proof_time, format.format(java.util.Date(it))))
            }
            reading.summary?.let {
                Text("attestation: $it", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
            if (uiState.teeVendorRepairBusy) {
                Text(stringResource(R.string.settings_tee_diag_busy))
            }
            uiState.teeVendorRepairMessage?.let {
                Text("rkp: $it", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }

            TextButton(
                text = stringResource(R.string.settings_tee_diag_refresh),
                enabled = !repairing,
                onClick = actions.onRefreshTeeDiagnostics,
            )
            TextButton(
                text = stringResource(R.string.settings_tee_diag_repair),
                enabled = !repairing && reading.current,
                onClick = actions.onRunTeeRepair,
            )
            TextButton(
                text = stringResource(R.string.settings_tee_diag_attestation),
                enabled = !repairing && reading.current,
                onClick = actions.onRunTeeAttestation,
            )
            if (uiState.teeVendorRepairAvailable) {
                TextButton(
                    text = stringResource(R.string.settings_tee_diag_rkp),
                    enabled = !repairing && reading.current,
                    onClick = actions.onRunTeeRkpRepair,
                )
            }
            TextButton(
                text = stringResource(R.string.settings_tee_diag_close),
                enabled = !uiState.teeRepairBusy && !uiState.teeVendorRepairBusy,
                onClick = actions.onCloseTeeDiagnostics,
            )
        }
    }
}
