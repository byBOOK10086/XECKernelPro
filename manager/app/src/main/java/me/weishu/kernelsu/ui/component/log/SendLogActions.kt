package me.weishu.kernelsu.ui.component.log

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.BuildConfig
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.component.dialog.LoadingDialogHandle
import me.weishu.kernelsu.ui.util.getBugreportFile
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

data class SendLogActions(
    val save: () -> Unit,
    val share: () -> Unit,
)

@Composable
fun rememberSendLogActions(loadingDialog: LoadingDialogHandle): SendLogActions {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val logSavedText = stringResource(R.string.log_saved)
    val sendLogText = stringResource(R.string.send_log)
    val exportBugreportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/gzip"),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            loadingDialog.show()
            val failure = runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { output ->
                        getBugreportFile(context).inputStream().use { input ->
                            input.copyTo(output)
                        }
                    } ?: error("cannot open target document")
                }
            }.exceptionOrNull()
            loadingDialog.hide()
            if (failure is CancellationException) throw failure
            val message = if (failure == null) {
                logSavedText
            } else {
                resources.getString(R.string.log_save_failed)
            }
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    return SendLogActions(
        save = {
            val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH_mm")
            val current = LocalDateTime.now().format(formatter)
            exportBugreportLauncher.launch("XECKernelUltra_bugreport_${current}.tar.gz")
        },
        share = {
            scope.launch {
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
                if (failure is CancellationException) throw failure
                if (failure != null) {
                    Toast.makeText(
                        context,
                        R.string.log_save_failed,
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        },
    )
}
