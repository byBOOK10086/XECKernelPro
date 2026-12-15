package me.weishu.kernelsu.ui.screen.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.R

/**
 * TEE 诊断与修复面板（S-04）：把此前不可达的 TeeDiagnostics / TeeAttestation /
 * RkpRepair 接到设置页。展示引擎进程、keystore2 注入、keybox 校验（根/吊销/天数）、
 * 检测器路由与 boot 属性；修复与 RKP 重签失败会明确显示原因，不再静默。
 */
@Composable
fun TeeDiagnosticsDialog(
    uiState: SettingsUiState,
    actions: SettingsScreenActions,
) {
    if (!uiState.teeDiagnosticsOpen) return
    val repairing = uiState.teeRepairBusy || uiState.teeVendorRepairBusy ||
        uiState.teeDiagnosticsBusy || uiState.teeAttestationBusy
    AlertDialog(
        onDismissRequest = { if (!repairing) actions.onCloseTeeDiagnostics() },
        title = { Text(stringResource(R.string.settings_tee_diag_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (uiState.teeDiagnosticsBusy) {
                    Text(stringResource(R.string.settings_tee_diag_busy))
                }
                val snapshot = uiState.teeDiagnostics
                if (snapshot == null) {
                    if (!uiState.teeDiagnosticsBusy) {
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
                uiState.teeAttestationSummary?.let {
                    Text("attestation: $it", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
                if (uiState.teeVendorRepairBusy) {
                    Text(stringResource(R.string.settings_tee_diag_busy))
                }
                uiState.teeVendorRepairMessage?.let {
                    Text("rkp: $it", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }

                TextButton(
                    onClick = actions.onRefreshTeeDiagnostics,
                    enabled = !repairing,
                ) { Text(stringResource(R.string.settings_tee_diag_refresh)) }
                TextButton(
                    onClick = actions.onRunTeeRepair,
                    enabled = !repairing,
                ) { Text(stringResource(R.string.settings_tee_diag_repair)) }
                TextButton(
                    onClick = actions.onRunTeeAttestation,
                    enabled = !repairing,
                ) { Text(stringResource(R.string.settings_tee_diag_attestation)) }
                if (uiState.teeVendorRepairAvailable) {
                    TextButton(
                        onClick = actions.onRunTeeRkpRepair,
                        enabled = !repairing,
                    ) { Text(stringResource(R.string.settings_tee_diag_rkp)) }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = actions.onCloseTeeDiagnostics,
                enabled = !uiState.teeRepairBusy && !uiState.teeVendorRepairBusy,
            ) { Text(stringResource(R.string.settings_tee_diag_close)) }
        },
    )
}
