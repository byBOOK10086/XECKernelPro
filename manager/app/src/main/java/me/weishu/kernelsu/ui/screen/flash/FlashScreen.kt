package me.weishu.kernelsu.ui.screen.flash

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.compose.dropUnlessResumed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.Natives
import me.weishu.kernelsu.R
import me.weishu.kernelsu.data.repository.isSoftRebootPreferred
import me.weishu.kernelsu.ui.navigation3.LocalNavigator
import me.weishu.kernelsu.ui.util.clearStuckBootTxn
import me.weishu.kernelsu.ui.util.reboot

@Composable
fun FlashScreen(flashIt: FlashIt) {
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf("") }
    val logContent = remember { StringBuilder() }
    var showRebootAction by rememberSaveable { mutableStateOf(false) }
    // ksud 在存在未确认的引导事务时拒绝一切刷写，且没有 UI 手段解除；
    // 这里把那条错误变成一个可点的清除动作，避免用户只能等重启或手动删文件。
    var showStuckBootTxn by rememberSaveable { mutableStateOf(false) }
    var flashingStatus by rememberSaveable { mutableStateOf(FlashingStatus.FLASHING) }
    var actionInProgress by rememberSaveable { mutableStateOf(false) }
    val needJailbreakWarning = flashIt is FlashIt.FlashBoot && Natives.isLateLoadMode
    // 修补型流程（选择文件 / 下载远端 boot）只产出补丁镜像、不写分区 —— 成功页
    // 不能再说"刷写完成"，也不能给"重启生效"（根本没刷进去）。
    val patchOnly = (flashIt is FlashIt.FlashBoot && flashIt.boot != null) || flashIt is FlashIt.DownloadBoot
    // Soft reboot keeps the jailbreak and still applies modules
    val softReboot = flashIt is FlashIt.FlashModules && isSoftRebootPreferred()
    var flashingEnabled by rememberSaveable { mutableStateOf(!needJailbreakWarning) }
    fun showMessage(message: String) {
        scope.launch {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    FlashEffect(
        flashIt = flashIt,
        text = text,
        logContent = logContent,
        onTextUpdate = { updated ->
            text = updated
            if (!showStuckBootTxn && updated.contains("boot transaction is already pending")) {
                showStuckBootTxn = true
            }
        },
        onShowRebootChange = { showRebootAction = it },
        onFlashingStatusChange = { flashingStatus = it },
        enabled = flashingEnabled,
    )

    val state = FlashUiState(
        text = text,
        showRebootAction = showRebootAction,
        flashingStatus = flashingStatus,
        showJailbreakWarning = needJailbreakWarning && !flashingEnabled,
        showStuckBootTxn = showStuckBootTxn,
        rebootLabelRes = if (softReboot) R.string.reboot_soft else R.string.reboot,
        actionInProgress = actionInProgress,
        patchOnly = patchOnly,
    )
    val actions = FlashScreenActions(
        onBack = dropUnlessResumed { navigator.pop() },
        onSaveLog = saveLog(logContent, scope) { showMessage(it) },
        onReboot = {
            actionInProgress = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        reboot(if (softReboot) "soft_reboot" else "")
                    }
                } finally {
                    actionInProgress = false
                }
            }
        },
        onClose = dropUnlessResumed { navigator.pop() },
        onConfirmJailbreakWarning = { flashingEnabled = true },
        onClearStuckBootTxn = {
            scope.launch {
                val cleared = withContext(Dispatchers.IO) { clearStuckBootTxn() }
                showStuckBootTxn = false
                showMessage(
                    resources.getString(
                        if (cleared) R.string.flash_boot_txn_cleared else R.string.flash_boot_txn_clear_failed
                    )
                )
            }
        },
        onDismissJailbreakWarning = dropUnlessResumed { navigator.pop() },
    )

    FlashScreenMiuix(state, actions)
}
