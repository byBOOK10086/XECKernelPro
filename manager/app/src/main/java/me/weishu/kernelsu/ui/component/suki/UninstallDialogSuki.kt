package me.weishu.kernelsu.ui.component.suki

import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.design.sukisu.SukiDialog
import me.weishu.kernelsu.ui.design.sukisu.SukiDialogAction
import me.weishu.kernelsu.ui.design.sukisu.SukiRow
import me.weishu.kernelsu.ui.design.sukisu.SukiTrailing
import me.weishu.kernelsu.ui.design.sukisu.rememberSukiConfirmDialog
import me.weishu.kernelsu.ui.navigation3.LocalNavigator
import me.weishu.kernelsu.ui.navigation3.Route
import me.weishu.kernelsu.ui.screen.flash.FlashIt
import me.weishu.kernelsu.ui.screen.flash.UninstallType
import me.weishu.kernelsu.ui.screen.flash.UninstallType.NONE
import me.weishu.kernelsu.ui.screen.flash.UninstallType.PERMANENT
import me.weishu.kernelsu.ui.screen.flash.UninstallType.RESTORE_STOCK_IMAGE
import me.weishu.kernelsu.ui.screen.flash.UninstallType.TEMPORARY

/**
 * Uninstall sheet, second UI layer.
 *
 * Same options as the first-layer dialog (PERMANENT / RESTORE_STOCK_IMAGE; TEMPORARY stays
 * commented out), same confirm step, same `navigator.push(Route.Flash(...))` calls.
 */
@Composable
fun UninstallDialogSuki(
    show: Boolean,
    onDismissRequest: () -> Unit
) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val options = listOf(
        // TEMPORARY,
        PERMANENT,
        RESTORE_STOCK_IMAGE
    )
    val showTodo = {
        Toast.makeText(context, "TODO", Toast.LENGTH_SHORT).show()
    }
    val showConfirmDialog = remember(show) { mutableStateOf(false) }
    val runType = remember(show) { mutableStateOf<UninstallType?>(null) }

    val run = { type: UninstallType ->
        when (type) {
            PERMANENT -> navigator.push(Route.Flash(FlashIt.FlashUninstall))

            RESTORE_STOCK_IMAGE -> navigator.push(Route.Flash(FlashIt.FlashRestore))

            TEMPORARY -> showTodo()
            NONE -> Unit
        }
    }

    SukiDialog(
        show = show,
        onDismissRequest = onDismissRequest,
        title = stringResource(R.string.uninstall),
    ) {
        // Action rows, not navigation: no chevron, like the first-layer rows. The first row
        // of a group draws no top line.
        options.forEachIndexed { index, type ->
            SukiRow(
                title = stringResource(type.title),
                leading = type.icon,
                trailing = SukiTrailing.None,
                divider = index != 0,
                onClick = {
                    showConfirmDialog.value = true
                    runType.value = type
                },
            )
        }
        SukiDialogAction(
            text = stringResource(android.R.string.cancel),
            modifier = Modifier.fillMaxWidth(),
            onClick = onDismissRequest,
        )
    }
    val confirmDialog = rememberSukiConfirmDialog(
        onConfirm = {
            showConfirmDialog.value = false
            onDismissRequest()
            runType.value?.let { type ->
                run(type)
            }
        },
        onDismiss = {
            showConfirmDialog.value = false
        }
    )
    val dialogTitle = runType.value?.let { type ->
        options.find { it == type }?.let { stringResource(it.title) }
    } ?: ""
    val dialogContent = runType.value?.let { type ->
        options.find { it == type }?.let { stringResource(it.message) }
    }
    if (showConfirmDialog.value) {
        confirmDialog.showConfirm(title = dialogTitle, content = dialogContent)
    }
}
