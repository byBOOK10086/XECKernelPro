package me.weishu.kernelsu.ui.component.miuix

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.component.dialog.LoadingDialogHandle
import me.weishu.kernelsu.ui.component.dialog.XDialog
import me.weishu.kernelsu.ui.component.dialog.XDialogTitle
import me.weishu.kernelsu.ui.component.log.rememberSendLogActions
import me.weishu.kernelsu.ui.design.panel.Xc8DialogAction
import me.weishu.kernelsu.ui.design.panel.Xc8Row
import me.weishu.kernelsu.ui.design.token.Xc

@Composable
fun SendLogDialog(
    show: Boolean,
    onDismissRequest: () -> Unit,
    loadingDialog: LoadingDialogHandle,
) {
    val actions = rememberSendLogActions(loadingDialog)
    XDialog(show = show, onDismissRequest = onDismissRequest) {
        XDialogTitle(text = stringResource(R.string.send_log))
        Xc8Row(
            title = stringResource(R.string.save_log),
            leading = Icons.Rounded.Save,
            onClick = {
                actions.save()
                onDismissRequest()
            },
        )
        Xc8Row(
            title = stringResource(R.string.send_log),
            leading = Icons.Rounded.Share,
            onClick = {
                onDismissRequest()
                actions.share()
            },
        )
        Row(modifier = Modifier.fillMaxWidth()) {
            Xc8DialogAction(
                text = stringResource(android.R.string.cancel),
                color = Xc.colors.textSecondary,
                modifier = Modifier.weight(1f),
                onClick = onDismissRequest,
            )
        }
    }
}
