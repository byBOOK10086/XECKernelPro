package me.weishu.kernelsu.ui.screen.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.component.dialog.XDialog
import me.weishu.kernelsu.ui.component.dialog.XDialogTitle
import me.weishu.kernelsu.ui.design.panel.Xc8Button
import me.weishu.kernelsu.ui.design.panel.Xc8Note
import me.weishu.kernelsu.ui.design.panel.Xc8Panel
import me.weishu.kernelsu.ui.design.panel.Xc8Row
import me.weishu.kernelsu.ui.design.panel.Xc8SectionLabel
import me.weishu.kernelsu.ui.design.panel.Xc8Tag
import me.weishu.kernelsu.ui.design.panel.Xc8Tone
import me.weishu.kernelsu.ui.design.panel.Xc8Value
import me.weishu.kernelsu.ui.design.token.Xc
import me.weishu.kernelsu.ui.util.ExternalEngineError
import me.weishu.kernelsu.ui.util.ExternalEngineErrorKind
import me.weishu.kernelsu.ui.util.ExternalEngineKind
import me.weishu.kernelsu.ui.util.ExternalRestoreOutcome
import me.weishu.kernelsu.ui.util.ExternalRestoreReport
import me.weishu.kernelsu.ui.util.ExternalRestoreStatus
import me.weishu.kernelsu.ui.util.SuppressedExternalEngine
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

/**
 * TEE 诊断与修复面板（S-04 / M-2 / M-5）。
 *
 * 分组展示引擎注入、keybox 与 OMK、路由启动状态以及外部引擎压制情况。
 * 正常分组默认折叠，异常分组默认展开；错误统一使用 danger 语义色。
 * 外部引擎恢复必须经过二次确认，并逐项展示 restored / conflict / failed，
 * 不会把 `failed > 0` 的恢复报告显示成完全成功。
 */
@Composable
fun TeeDiagnosticsDialog(
    uiState: SettingsUiState,
    actions: SettingsScreenActions,
) {
    if (!uiState.teeDiagnosticsOpen) return
    val blocking = uiState.teeRepairBusy || uiState.teeVendorRepairBusy || uiState.externalRestoreBusy
    val working = blocking || uiState.teeDiagnosticsBusy || uiState.teeAttestationBusy
    val anyBusy = working || uiState.externalEnginesBusy

    XDialog(
        show = true,
        onDismissRequest = { if (!blocking) actions.onCloseTeeDiagnostics() },
    ) {
        XDialogTitle(text = stringResource(R.string.settings_tee_diag_title))
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val snapshot = uiState.teeDiagnostics
            when {
                snapshot != null -> {
                    if (snapshot.errors.isNotEmpty()) {
                        Xc8Panel {
                            Xc8Row(
                                title = stringResource(R.string.settings_tee_diag_errors),
                                trailing = {
                                    Xc8Tag(
                                        text = stringResource(R.string.settings_tee_diag_result_failed),
                                        tone = Xc8Tone.Danger,
                                    )
                                },
                            )
                            DiagMessage(snapshot.errors.joinToString("\n"), color = Xc.colors.danger)
                        }
                    }
                    EngineCard(snapshot)
                    KeyboxCard(snapshot)
                    RouteCard(snapshot)
                    if (snapshot.logLines.isNotEmpty()) {
                        EngineLogPanel(snapshot.logLines)
                    }
                }
                uiState.teeDiagnosticsBusy -> Xc8Note(stringResource(R.string.settings_tee_diag_busy))
                else -> Xc8Note(stringResource(R.string.settings_tee_diag_none))
            }

            val showResults = uiState.teeRepairBusy || uiState.teeRepairSteps.isNotEmpty() ||
                uiState.teeRepairMessage != null || uiState.teeAttestationBusy ||
                uiState.teeAttestationSummary != null || uiState.teeVendorRepairBusy ||
                uiState.teeVendorRepairMessage != null
            if (showResults) {
                Xc8SectionLabel(stringResource(R.string.settings_tee_diag_section_results))
                OperationResultsPanel(uiState)
            }

            ExternalEnginesSection(
                uiState = uiState,
                canInteract = !anyBusy,
                onRestore = actions.onRestoreExternalEngines,
            )

            Xc8Button(
                text = stringResource(R.string.settings_tee_diag_refresh),
                modifier = Modifier.fillMaxWidth(),
                primary = true,
                enabled = !anyBusy,
                onClick = actions.onRefreshTeeDiagnostics,
            )
            Xc8Button(
                text = stringResource(R.string.settings_tee_diag_repair),
                modifier = Modifier.fillMaxWidth(),
                enabled = !anyBusy,
                onClick = actions.onRunTeeRepair,
            )
            Xc8Button(
                text = stringResource(R.string.settings_tee_diag_attestation),
                modifier = Modifier.fillMaxWidth(),
                enabled = !anyBusy,
                onClick = actions.onRunTeeAttestation,
            )
            if (uiState.teeVendorRepairAvailable) {
                Xc8Button(
                    text = stringResource(R.string.settings_tee_diag_rkp),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !anyBusy,
                    onClick = actions.onRunTeeRkpRepair,
                )
            }
            Xc8Button(
                text = stringResource(R.string.settings_tee_diag_close),
                modifier = Modifier.fillMaxWidth(),
                enabled = !blocking,
                onClick = actions.onCloseTeeDiagnostics,
            )
        }
    }
}

@Composable
private fun EngineCard(snapshot: TeeDiagnostics.Snapshot) {
    val running = snapshot.engineEnabled && snapshot.engineDir != null &&
        snapshot.enginePid > 0 && snapshot.engineInjected == true
    val badge = when {
        !snapshot.engineEnabled -> stringResource(R.string.settings_tee_diag_disabled)
        running -> stringResource(R.string.settings_tee_diag_result_ok)
        else -> stringResource(R.string.settings_tee_diag_needs_attention)
    }
    val tone = when {
        !snapshot.engineEnabled -> Xc8Tone.Neutral
        running -> Xc8Tone.Success
        else -> Xc8Tone.Danger
    }
    DiagCard(
        title = stringResource(R.string.settings_tee_diag_section_engine),
        badge = badge,
        tone = tone,
        initiallyExpanded = snapshot.engineEnabled && !running,
    ) {
        Xc8Row(
            title = stringResource(R.string.settings_tee_diag_engine),
            subtitle = snapshot.engineDir ?: "—",
            trailing = {
                Xc8Tag(
                    text = stringResource(
                        if (snapshot.engineEnabled) {
                            R.string.settings_tee_diag_enabled
                        } else {
                            R.string.settings_tee_diag_disabled
                        },
                    ),
                    tone = if (snapshot.engineEnabled) Xc8Tone.Success else Xc8Tone.Neutral,
                )
            },
        )
        Xc8Row(
            title = stringResource(R.string.settings_tee_diag_engine_pid),
            trailing = {
                if (snapshot.enginePid > 0) {
                    Xc8Tag(
                        text = stringResource(R.string.settings_tee_diag_pid, snapshot.enginePid),
                        tone = Xc8Tone.Success,
                    )
                } else {
                    Xc8Tag(
                        text = stringResource(R.string.settings_tee_diag_not_running),
                        tone = if (snapshot.engineEnabled) Xc8Tone.Danger else Xc8Tone.Neutral,
                    )
                }
            },
        )
        Xc8Row(
            title = stringResource(R.string.settings_tee_diag_injection),
            trailing = {
                val label = when (snapshot.engineInjected) {
                    true -> R.string.settings_tee_diag_injected
                    false -> R.string.settings_tee_diag_not_injected
                    null -> R.string.settings_tee_diag_unknown
                }
                val tagTone = when (snapshot.engineInjected) {
                    true -> Xc8Tone.Success
                    false -> if (snapshot.engineEnabled) Xc8Tone.Danger else Xc8Tone.Neutral
                    null -> Xc8Tone.Neutral
                }
                Xc8Tag(text = stringResource(label), tone = tagTone)
            },
        )
        Xc8Row(
            title = stringResource(R.string.settings_tee_diag_daemon),
            trailing = {
                when {
                    snapshot.daemonPid > 0 -> Xc8Tag(
                        text = stringResource(R.string.settings_tee_diag_pid, snapshot.daemonPid),
                        tone = Xc8Tone.Success,
                    )
                    !snapshot.daemonBinary -> Xc8Tag(
                        text = stringResource(R.string.settings_tee_diag_daemon_missing),
                        tone = if (snapshot.engineEnabled) Xc8Tone.Warning else Xc8Tone.Neutral,
                    )
                    else -> Xc8Tag(
                        text = stringResource(R.string.settings_tee_diag_not_running),
                        tone = Xc8Tone.Neutral,
                    )
                }
            },
        )
    }
}

@Composable
private fun KeyboxCard(snapshot: TeeDiagnostics.Snapshot) {
    val keybox = snapshot.keybox
    val days = snapshot.keyboxDaysLeft
    val omkRelevant = snapshot.engineDir != null || snapshot.enginePid > 0
    val definitelyBad = !snapshot.keyboxPresent || keybox?.ok == false ||
        (days != null && days < 1) ||
        (omkRelevant && (snapshot.omkPresent == false || snapshot.omkConsistent == false))
    val undetermined = snapshot.engineEnabled && (
        (snapshot.keyboxPresent && keybox == null) ||
            (omkRelevant && snapshot.omkConsistent == null)
        )
    val tone = when {
        definitelyBad -> Xc8Tone.Danger
        undetermined -> Xc8Tone.Warning
        else -> Xc8Tone.Success
    }
    val badge = when {
        definitelyBad -> stringResource(R.string.settings_tee_diag_result_failed)
        undetermined -> stringResource(R.string.settings_tee_diag_unknown)
        else -> stringResource(R.string.settings_tee_diag_result_ok)
    }
    DiagCard(
        title = stringResource(R.string.settings_tee_diag_section_keybox),
        badge = badge,
        tone = tone,
        initiallyExpanded = definitelyBad || undetermined,
    ) {
        Xc8Row(
            title = stringResource(R.string.settings_tee_diag_keybox),
            subtitle = when {
                days == null -> null
                days < 0 -> {
                    val expiredDays = -days
                    pluralStringResource(
                        R.plurals.settings_tee_diag_expired_days,
                        expiredDays.coerceIn(1, Int.MAX_VALUE.toLong()).toInt(),
                        expiredDays,
                    )
                }
                else -> stringResource(R.string.settings_tee_diag_days_left, days)
            },
            trailing = {
                if (!snapshot.keyboxPresent) {
                    Xc8Tag(
                        text = stringResource(R.string.settings_tee_diag_keybox_missing),
                        tone = Xc8Tone.Danger,
                    )
                } else {
                    Xc8Tag(
                        text = stringResource(R.string.settings_tee_diag_keybox_present),
                        tone = Xc8Tone.Neutral,
                    )
                }
            },
        )
        if (snapshot.keyboxPresent) {
            Xc8Row(
                title = stringResource(R.string.settings_tee_diag_check_result),
                trailing = {
                    when (keybox?.ok) {
                        true -> Xc8Tag(
                            text = stringResource(R.string.settings_tee_diag_keybox_valid),
                            tone = Xc8Tone.Success,
                        )
                        false -> Xc8Tag(
                            text = stringResource(R.string.settings_tee_diag_keybox_invalid),
                            tone = Xc8Tone.Danger,
                        )
                        null -> Xc8Tag(
                            text = stringResource(R.string.settings_tee_diag_unknown),
                            tone = Xc8Tone.Neutral,
                        )
                    }
                },
            )
        }
        if (keybox != null) {
            val identity = listOfNotNull(keybox.deviceId, keybox.rootType).joinToString(" · ")
            if (identity.isNotBlank()) {
                Xc8Row(
                    title = stringResource(R.string.settings_tee_diag_keybox_identity),
                    subtitle = identity,
                )
            }
            val revocation = keybox.revocation?.takeIf { it.isNotBlank() }
            if (revocation != null) {
                Xc8Row(
                    title = stringResource(R.string.settings_tee_diag_keybox_revocation),
                    subtitle = revocation,
                )
            }
            if (keybox.errors.isNotEmpty()) {
                DiagMessage(keybox.errors.joinToString("\n"), color = Xc.colors.danger)
            }
        }
        val omkTone = when (snapshot.omkConsistent) {
            true -> Xc8Tone.Success
            false -> Xc8Tone.Danger
            null -> Xc8Tone.Neutral
        }
        val omkLabel = when (snapshot.omkConsistent) {
            true -> R.string.settings_tee_diag_omk_consistent
            false -> R.string.settings_tee_diag_omk_inconsistent
            null -> R.string.settings_tee_diag_omk_unknown
        }
        val omkDetail = stringResource(
            R.string.settings_tee_diag_omk_detail,
            shortSha(snapshot.liveSha),
            shortSha(snapshot.carrierOmkSha),
            shortSha(snapshot.omkSha),
        )
        val omkMethod = snapshot.omkCheckMethod?.let {
            stringResource(R.string.settings_tee_diag_omk_method, it)
        }
        Xc8Row(
            title = stringResource(R.string.settings_tee_diag_omk),
            subtitle = listOfNotNull(omkDetail, omkMethod).joinToString("\n"),
            trailing = { Xc8Tag(text = stringResource(omkLabel), tone = omkTone) },
        )
    }
}

@Composable
private fun RouteCard(snapshot: TeeDiagnostics.Snapshot) {
    val route = snapshot.detectorRoute?.trim().orEmpty()
    val healthy = route.startsWith("on")
    val tone = if (healthy) Xc8Tone.Success else Xc8Tone.Danger
    val badge = if (healthy) {
        stringResource(R.string.settings_tee_diag_result_ok)
    } else {
        stringResource(R.string.settings_tee_diag_needs_attention)
    }
    DiagCard(
        title = stringResource(R.string.settings_tee_diag_section_route),
        badge = badge,
        tone = tone,
        initiallyExpanded = !healthy,
    ) {
        Xc8Row(
            title = stringResource(R.string.settings_tee_diag_detector_route),
            subtitle = route.ifEmpty { "—" },
            trailing = { Xc8Tag(text = badge, tone = tone) },
        )
        Xc8Row(
            title = stringResource(R.string.settings_tee_diag_targets),
            subtitle = stringResource(
                R.string.settings_tee_diag_targets_value,
                snapshot.targetCount,
                snapshot.targetForge,
                snapshot.targetPatch,
                snapshot.targetAuto,
            ),
        )
        Xc8Row(
            title = stringResource(R.string.settings_tee_diag_boot_state),
            subtitle = listOf(
                snapshot.bootStateProp,
                snapshot.flashLockedProp,
                snapshot.deviceStateProp,
            ).joinToString(" / ") { it ?: "—" },
        )
        Xc8Row(
            title = stringResource(R.string.settings_tee_diag_rkp_tool),
            subtitle = snapshot.realRepairTool ?: "—",
        )
        Xc8Row(
            title = stringResource(R.string.settings_tee_diag_cache_age),
            trailing = {
                Xc8Value(
                    TeeAttestation.cacheAgeMs()?.let {
                        stringResource(R.string.settings_tee_diag_cache_ms, it)
                    } ?: "—",
                )
            },
        )
    }
}

@Composable
private fun EngineLogPanel(lines: List<String>) {
    var expanded by remember(lines) { mutableStateOf(false) }
    Xc8Panel {
        Xc8Row(
            title = stringResource(R.string.settings_tee_diag_log),
            trailing = {
                Xc8Tag(
                    text = stringResource(
                        if (expanded) {
                            R.string.settings_tee_diag_log_hide
                        } else {
                            R.string.settings_tee_diag_log_show
                        },
                    ),
                    tone = Xc8Tone.Neutral,
                )
            },
            onClick = { expanded = !expanded },
        )
        if (expanded) {
            Text(
                text = lines.joinToString("\n"),
                style = Xc.typography.mono,
                color = Xc.colors.textSecondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun OperationResultsPanel(uiState: SettingsUiState) {
    Xc8Panel {
        if (uiState.teeRepairBusy || uiState.teeAttestationBusy || uiState.teeVendorRepairBusy) {
            DiagMessage(stringResource(R.string.settings_tee_diag_busy), color = Xc.colors.textMuted)
        }
        uiState.teeRepairSteps.forEach { step ->
            Xc8Row(
                title = step.label,
                subtitle = step.detail,
                trailing = {
                    Xc8Tag(
                        text = stringResource(
                            if (step.ok) {
                                R.string.settings_tee_diag_result_ok
                            } else {
                                R.string.settings_tee_diag_result_failed
                            },
                        ),
                        tone = if (step.ok) Xc8Tone.Success else Xc8Tone.Danger,
                    )
                },
            )
        }
        uiState.teeRepairMessage?.let {
            DiagMessage(
                text = stringResource(R.string.settings_tee_diag_repair_failed, it),
                color = Xc.colors.danger,
            )
        }
        uiState.teeAttestationSummary?.let {
            Xc8Row(title = stringResource(R.string.settings_tee_diag_attestation_result))
            DiagMessage(it)
        }
        uiState.teeVendorRepairMessage?.let {
            Xc8Row(title = stringResource(R.string.settings_tee_diag_rkp_result))
            DiagMessage(it)
        }
    }
}

@Composable
private fun ExternalEnginesSection(
    uiState: SettingsUiState,
    canInteract: Boolean,
    onRestore: () -> Unit,
) {
    var confirming by remember(uiState.externalEngines) { mutableStateOf(false) }
    val canRestore = uiState.externalEngines.isNotEmpty() &&
        uiState.externalEnginesError == null &&
        !uiState.externalRestoreBusy &&
        !uiState.externalEnginesBusy &&
        canInteract

    Xc8SectionLabel(stringResource(R.string.settings_tee_diag_section_external))
    Xc8Panel {
        when {
            uiState.externalEnginesError != null -> DiagMessage(
                text = externalErrorText(uiState.externalEnginesError),
                color = Xc.colors.danger,
            )
            uiState.externalEngines.isNotEmpty() -> uiState.externalEngines.forEach {
                SuppressedEngineRow(it)
            }
            uiState.externalEnginesBusy || !uiState.externalEnginesLoaded -> DiagMessage(
                text = stringResource(R.string.settings_tee_diag_external_loading),
                color = Xc.colors.textMuted,
            )
            else -> DiagMessage(
                text = stringResource(R.string.settings_tee_diag_external_none),
                color = Xc.colors.textMuted,
            )
        }
        if (uiState.externalEnginesBusy && uiState.externalEnginesLoaded) {
            DiagMessage(
                text = stringResource(R.string.settings_tee_diag_external_loading),
                color = Xc.colors.textMuted,
            )
        }
        if (uiState.externalRestoreBusy) {
            DiagMessage(
                text = stringResource(R.string.settings_tee_diag_external_busy),
                color = Xc.colors.textMuted,
            )
        }
        uiState.externalRestoreReport?.let { RestoreReportPanel(it) }
        uiState.externalRestoreError?.let {
            DiagMessage(text = externalErrorText(it), color = Xc.colors.danger)
        }

        if (canRestore) {
            if (confirming) {
                DiagMessage(
                    text = stringResource(R.string.settings_tee_diag_external_confirm),
                    color = Xc.colors.textSecondary,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Xc8Button(
                        text = stringResource(R.string.settings_tee_diag_cancel),
                        modifier = Modifier.weight(1f),
                        onClick = { confirming = false },
                    )
                    Xc8Button(
                        text = stringResource(R.string.settings_tee_diag_external_confirm_action),
                        modifier = Modifier.weight(1f),
                        primary = true,
                        onClick = {
                            confirming = false
                            onRestore()
                        },
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Xc8Button(
                        text = stringResource(R.string.settings_tee_diag_external_restore),
                        modifier = Modifier.fillMaxWidth(),
                        primary = true,
                        onClick = { confirming = true },
                    )
                }
            }
        }
    }
}

@Composable
private fun SuppressedEngineRow(engine: SuppressedExternalEngine) {
    val kindLabel = stringResource(
        when (engine.kind) {
            ExternalEngineKind.MARKER -> R.string.settings_tee_diag_external_kind_marker
            ExternalEngineKind.MOVED_BACKUP -> R.string.settings_tee_diag_external_kind_moved
        },
    )
    val restorableLabel = stringResource(
        if (engine.restorable) {
            R.string.settings_tee_diag_external_restorable
        } else {
            R.string.settings_tee_diag_external_blocked
        },
    )
    Xc8Row(
        title = engine.id,
        subtitle = "$kindLabel · ${engine.moduleDir}",
        trailing = {
            Xc8Tag(
                text = restorableLabel,
                tone = if (engine.restorable) Xc8Tone.Success else Xc8Tone.Warning,
            )
        },
    )
}

@Composable
private fun RestoreReportPanel(report: ExternalRestoreReport) {
    if (report.outcomes.isEmpty()) {
        DiagMessage(
            text = stringResource(R.string.settings_tee_diag_external_none),
            color = Xc.colors.textMuted,
        )
        return
    }
    val summary = when {
        report.isCompleteSuccess -> stringResource(
            R.string.settings_tee_diag_external_done_all,
            report.restoredCount,
        )
        report.restoredCount == 0 -> stringResource(
            R.string.settings_tee_diag_external_done_none,
            report.failed,
        )
        else -> stringResource(
            R.string.settings_tee_diag_external_done_partial,
            report.restoredCount,
            report.failed,
        )
    }
    DiagMessage(
        text = summary,
        color = if (report.isCompleteSuccess) Xc.colors.success else Xc.colors.danger,
    )
    report.outcomes.forEach { RestoreOutcomeRow(it) }
}

@Composable
private fun RestoreOutcomeRow(outcome: ExternalRestoreOutcome) {
    val detail = outcome.detail?.takeIf { it.isNotBlank() }
    val reason = if (detail != null) {
        stringResource(R.string.settings_tee_diag_reason_detail, restoreReasonLabel(outcome.reason), detail)
    } else {
        restoreReasonLabel(outcome.reason)
    }
    val statusLabel = stringResource(
        when (outcome.status) {
            ExternalRestoreStatus.RESTORED -> R.string.settings_tee_diag_external_outcome_restored
            ExternalRestoreStatus.CONFLICT -> R.string.settings_tee_diag_external_outcome_conflict
            ExternalRestoreStatus.FAILED -> R.string.settings_tee_diag_external_outcome_failed
        },
    )
    val statusTone = when (outcome.status) {
        ExternalRestoreStatus.RESTORED -> Xc8Tone.Success
        ExternalRestoreStatus.CONFLICT -> Xc8Tone.Warning
        ExternalRestoreStatus.FAILED -> Xc8Tone.Danger
    }
    Xc8Row(
        title = outcome.id,
        subtitle = reason,
        trailing = { Xc8Tag(text = statusLabel, tone = statusTone) },
    )
}

@Composable
private fun restoreReasonLabel(reason: String): String = when (reason) {
    "target_exists" -> stringResource(R.string.settings_tee_diag_external_reason_target_exists)
    "marker_missing" -> stringResource(R.string.settings_tee_diag_external_reason_marker_missing)
    "backup_missing" -> stringResource(R.string.settings_tee_diag_external_reason_backup_missing)
    "moved_back" -> stringResource(R.string.settings_tee_diag_external_reason_moved_back)
    "marker_removed_disable_removed" ->
        stringResource(R.string.settings_tee_diag_external_reason_disable_removed)
    "marker_removed_disable_kept" ->
        stringResource(R.string.settings_tee_diag_external_reason_disable_kept)
    "marker_removed_no_disable" ->
        stringResource(R.string.settings_tee_diag_external_reason_no_disable)
    "io_error" -> stringResource(R.string.settings_tee_diag_external_reason_io_error)
    "incomplete_record" -> stringResource(R.string.settings_tee_diag_external_reason_incomplete)
    else -> reason
}

@Composable
private fun externalErrorText(error: ExternalEngineError): String {
    val headline = stringResource(
        when (error.kind) {
            ExternalEngineErrorKind.TIMEOUT -> R.string.settings_tee_diag_error_timeout
            ExternalEngineErrorKind.COMMAND_FAILED -> R.string.settings_tee_diag_error_command
            ExternalEngineErrorKind.MALFORMED_RESPONSE -> R.string.settings_tee_diag_error_malformed
            ExternalEngineErrorKind.INCONSISTENT_REPORT -> R.string.settings_tee_diag_error_inconsistent
        },
    )
    val detail = error.detail?.takeIf { it.isNotBlank() } ?: return headline
    return stringResource(R.string.settings_tee_diag_error_detail, headline, detail)
}

@Composable
private fun DiagCard(
    title: String,
    badge: String,
    tone: Xc8Tone,
    initiallyExpanded: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by remember(title, initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    Xc8Panel {
        Xc8Row(
            title = title,
            trailing = {
                Xc8Tag(text = badge, tone = tone)
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = Xc.colors.textMuted,
                    modifier = Modifier
                        .size(18.dp)
                        .rotate(if (expanded) 180f else 0f),
                )
            },
            onClick = { expanded = !expanded },
        )
        if (expanded) content()
    }
}

@Composable
private fun DiagMessage(
    text: String,
    color: Color = Xc.colors.textSecondary,
) {
    Text(
        text = text,
        style = Xc.typography.caption,
        color = color,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
    )
}

private fun shortSha(sha: String?): String = sha?.take(12) ?: "—"
