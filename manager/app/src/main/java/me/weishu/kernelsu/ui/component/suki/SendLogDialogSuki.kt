package me.weishu.kernelsu.ui.component.suki

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.BuildConfig
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.component.dialog.LoadingDialogHandle
import me.weishu.kernelsu.ui.component.preinitBootStatusText
import me.weishu.kernelsu.ui.design.sukisu.SukiDialog
import me.weishu.kernelsu.ui.design.sukisu.SukiDialogAction
import me.weishu.kernelsu.ui.design.sukisu.SukiRow
import me.weishu.kernelsu.ui.design.sukisu.SukiTrailing
import me.weishu.kernelsu.ui.util.getBugreportFile
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Send-log sheet, second UI layer.
 *
 * Same two actions as the first-layer dialog: save the bugreport through the system
 * document picker, or share it through FileProvider. Same toasts, same [loadingDialog].
 * The launcher is registered here, outside the dialog body, so it stays registered while
 * the sheet is hidden.
 */
@Composable
fun SendLogDialogSuki(
    show: Boolean,
    onDismissRequest: () -> Unit,
    loadingDialog: LoadingDialogHandle,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val logSavedText = stringResource(R.string.log_saved)
    val sendLogText = stringResource(R.string.send_log)
    val exportBugreportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/gzip")
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            loadingDialog.show()
            val failure = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { output ->
                    getBugreportFile(context).inputStream().use {
                        it.copyTo(output)
                    }
                } ?: throw IllegalStateException("cannot open target document")
            }.exceptionOrNull()
            loadingDialog.hide()
            val message = if (failure == null) logSavedText else context.getString(R.string.log_save_failed)
            withContext(Dispatchers.Main) {
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }
    SukiDialog(
        show = show,
        onDismissRequest = onDismissRequest,
        title = stringResource(R.string.send_log),
    ) {
        preinitBootStatusText(show)?.let { status ->
            SukiRow(title = stringResource(R.string.preinit_boot_status), subtitle = status, trailing = SukiTrailing.None)
        }
        // Action rows, not navigation: no chevron, like the first-layer rows.
        SukiRow(
            title = stringResource(id = R.string.save_log),
            leading = Icons.Rounded.Save,
            trailing = SukiTrailing.None,
            divider = false,
            onClick = {
                val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH_mm")
                val current = LocalDateTime.now().format(formatter)
                exportBugreportLauncher.launch("XECKernelUltra_bugreport_${current}.tar.gz")
                onDismissRequest()
            },
        )
        SukiRow(
            title = stringResource(id = R.string.send_log),
            leading = Icons.Rounded.Share,
            trailing = SukiTrailing.None,
            onClick = {
                scope.launch {
                    onDismissRequest()
                    // A failed generate / share only shows a toast: a FileProvider exception
                    // must not take the whole page down.
                    val failure = runCatching {
                        val bugreport = loadingDialog.withLoading {
                            withContext(Dispatchers.IO) {
                                getBugreportFile(context)
                            }
                        }
                        val uri: Uri = FileProvider.getUriForFile(
                            context,
                            "${BuildConfig.APPLICATION_ID}.fileprovider",
                            bugreport,
                        )
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            putExtra(Intent.EXTRA_STREAM, uri)
                            setDataAndType(uri, "application/gzip")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(shareIntent, sendLogText))
                    }.exceptionOrNull()
                    if (failure != null) {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(context, R.string.log_save_failed, Toast.LENGTH_LONG).show()
                        }
                    }
                }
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
