package me.weishu.kernelsu.ui.component.suki

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.component.dialog.LoadingDialogHandle
import me.weishu.kernelsu.ui.component.log.rememberSendLogActions
import me.weishu.kernelsu.ui.design.sukisu.SukiDialog
import me.weishu.kernelsu.ui.design.sukisu.SukiDialogAction
import me.weishu.kernelsu.ui.design.sukisu.SukiRow
import me.weishu.kernelsu.ui.design.sukisu.SukiTrailing

@Composable
fun SendLogDialogSuki(
    show: Boolean,
    onDismissRequest: () -> Unit,
    loadingDialog: LoadingDialogHandle,
) {
    val actions = rememberSendLogActions(loadingDialog)
    SukiDialog(
        show = show,
        onDismissRequest = onDismissRequest,
        title = stringResource(R.string.send_log),
    ) {
        SukiRow(
            title = stringResource(id = R.string.save_log),
            leading = Icons.Rounded.Save,
            trailing = SukiTrailing.None,
            divider = false,
            onClick = {
                actions.save()
                onDismissRequest()
            },
        )
        SukiRow(
            title = stringResource(id = R.string.send_log),
            leading = Icons.Rounded.Share,
            trailing = SukiTrailing.None,
            onClick = {
                onDismissRequest()
                actions.share()
            },
        )
        SukiDialogAction(
            text = stringResource(android.R.string.cancel),
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                onDismissRequest()
            },
        )
    }
}
