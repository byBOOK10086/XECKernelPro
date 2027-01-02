package me.weishu.kernelsu.ui.screen.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import java.util.concurrent.atomic.AtomicInteger
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.component.dialog.LocalXDialogHost
import me.weishu.kernelsu.ui.component.dialog.XDialogHost
import me.weishu.kernelsu.ui.component.dialog.XDialogHostState
import me.weishu.kernelsu.ui.util.ExternalEngineKind
import me.weishu.kernelsu.ui.util.ExternalRestoreOutcome
import me.weishu.kernelsu.ui.util.ExternalRestoreReport
import me.weishu.kernelsu.ui.util.ExternalRestoreStatus
import me.weishu.kernelsu.ui.util.SuppressedExternalEngine
import me.weishu.kernelsu.ui.theme.AppSettings
import me.weishu.kernelsu.ui.theme.ColorMode
import me.weishu.kernelsu.ui.theme.KernelSUTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TeeDiagnosticsDialogInstrumentedTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun diagnosticsExposeIssuesAndRequireConfirmationBeforeExternalRestore() {
        val restoreCalls = AtomicInteger()
        val context = composeRule.activity
        val external = SuppressedExternalEngine(
            id = "legacy-tee",
            kind = ExternalEngineKind.MARKER,
            moduleDir = "/data/adb/modules/legacy_tee",
            disablePath = null,
            markerPath = "/data/adb/modules/legacy_tee/disable",
            backupPath = null,
            restorable = true,
        )
        setDialogContent(
            SettingsUiState(
                teeDiagnosticsOpen = true,
                teeDiagnostics = unhealthySnapshot(),
                externalEngines = listOf(external),
                externalEnginesLoaded = true,
            ),
            onRestore = { restoreCalls.incrementAndGet() },
        )

        composeRule.onNodeWithText(context.getString(R.string.settings_tee_diag_title)).assertIsDisplayed()
        composeRule.onNodeWithText("engine missing").assertIsDisplayed()
        composeRule.onNodeWithText("legacy-tee").assertExists()

        val restoreLabel = context.getString(R.string.settings_tee_diag_external_restore)
        composeRule.onNodeWithText(restoreLabel).performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.settings_tee_diag_external_confirm))
            .performScrollTo()
            .assertIsDisplayed()
        assertEquals(0, restoreCalls.get())

        composeRule.onNodeWithText(context.getString(R.string.settings_tee_diag_external_confirm_action))
            .performScrollTo()
            .performClick()
        composeRule.runOnIdle { assertEquals(1, restoreCalls.get()) }
    }

    @Test
    fun partialRestoreReportNeverRendersAsCompleteSuccess() {
        val context = composeRule.activity
        val report = ExternalRestoreReport(
            failed = 1,
            outcomes = listOf(
                ExternalRestoreOutcome(
                    id = "restored-engine",
                    kind = ExternalEngineKind.MARKER,
                    status = ExternalRestoreStatus.RESTORED,
                    reason = "marker_removed_disable_removed",
                    detail = null,
                ),
                ExternalRestoreOutcome(
                    id = "conflicting-engine",
                    kind = ExternalEngineKind.MOVED_BACKUP,
                    status = ExternalRestoreStatus.CONFLICT,
                    reason = "target_exists",
                    detail = null,
                ),
            ),
        )
        setDialogContent(
            SettingsUiState(
                teeDiagnosticsOpen = true,
                externalRestoreReport = report,
            ),
            onRestore = {},
        )

        composeRule.onNodeWithText(
            context.getString(R.string.settings_tee_diag_external_done_partial, 1, 1),
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(
            context.getString(R.string.settings_tee_diag_external_outcome_conflict),
        ).assertExists()
        composeRule.onAllNodesWithText(
            context.getString(R.string.settings_tee_diag_external_done_all, 1),
        ).assertCountEquals(0)
    }

    private fun setDialogContent(state: SettingsUiState, onRestore: () -> Unit) {
        composeRule.setContent {
            KernelSUTheme(
                AppSettings(
                    colorMode = ColorMode.LIGHT,
                    keyColor = 0,
                    paletteStyle = PaletteStyle.TonalSpot,
                    colorSpec = ColorSpec.SpecVersion.SPEC_2025,
                ),
            ) {
                val host = remember { XDialogHostState() }
                CompositionLocalProvider(LocalXDialogHost provides host) {
                    TeeDiagnosticsDialog(
                        uiState = state,
                        actions = testActions(onRestore),
                    )
                    XDialogHost(state = host, backdrop = null)
                }
            }
        }
    }
}

private fun unhealthySnapshot() = TeeDiagnostics.Snapshot(
    engineDir = null,
    engineEnabled = true,
    enginePid = 0,
    engineInjected = false,
    daemonBinary = false,
    daemonPid = 0,
    keyboxPresent = false,
    keyboxBytes = 0,
    keyboxMtimeMs = null,
    keyboxCompat = false,
    keyboxGood = false,
    targetCount = 0,
    targetForge = 0,
    targetPatch = 0,
    targetAuto = 0,
    targetHasVerifier = false,
    detectorRoute = null,
    patchLine = null,
    bootStateProp = null,
    flashLockedProp = null,
    deviceStateProp = null,
    warrantyProp = null,
    logLines = emptyList(),
    remotePriority = false,
    patchPerPackage = 0,
    keybox = null,
    liveSha = null,
    carrierOmkPresent = false,
    omkPresent = false,
    carrierOmkSha = null,
    omkSha = null,
    omkConsistent = false,
    omkCheckMethod = null,
    realRepairTool = null,
    managerRouted = false,
    errors = listOf("engine missing"),
)

private fun testActions(onRestore: () -> Unit) = SettingsScreenActions(
    onSetCheckUpdate = {},
    onSetComponentTransparent = {},
    onSetPanelOpacity = {},
    onSetCheckModuleUpdate = {},
    onOpenKeyboxIssue = {},
    onOpenTheme = {},
    onOpenThemes = {},
    onOpenWallpaper = {},
    onOpenHomeCanvas = {},
    onOpenProfileTemplate = {},
    onOpenRemoteAssistant = {},
    onOpenUploadAccount = {},
    onCloseUploadAccount = {},
    onUploadAccountUserChange = {},
    onUploadAccountPassChange = {},
    onSaveUploadAccount = {},
    onClearUploadAccount = {},
    onOpenTools = {},
    onOpenSusfs = {},
    onSetSuCompatMode = {},
    onSetKernelUmountEnabled = {},
    onSetSelinuxHideEnabled = {},
    onSetSulogEnabled = {},
    onSetAdbRootEnabled = {},
    onSetDefaultUmountModules = {},
    onSetEnableWebDebugging = {},
    onSetAutoJailbreak = {},
    onSetSusfsEnabled = {},
    onSetTeeEngineEnabled = {},
    onOpenTeeDiagnostics = {},
    onCloseTeeDiagnostics = {},
    onRefreshTeeDiagnostics = {},
    onRestoreExternalEngines = onRestore,
    onRunTeeRepair = {},
    onRunTeeAttestation = {},
    onRunTeeRkpRepair = {},
    onSetUseSoftReboot = {},
    onOpenAbout = {},
)
