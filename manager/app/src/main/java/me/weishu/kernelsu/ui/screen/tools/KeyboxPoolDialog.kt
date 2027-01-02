package me.weishu.kernelsu.ui.screen.tools

import me.weishu.kernelsu.ui.design.token.Xc

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.component.dialog.XDialog
import me.weishu.kernelsu.ui.component.dialog.XDialogTitle
import me.weishu.kernelsu.ui.util.KeyboxGate
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import java.io.ByteArrayOutputStream
import java.text.DateFormat
import java.util.Date

/** Fetches on entry. Installation always requires selecting a row and pressing Apply. */
@Composable
fun KeyboxPoolDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pool by remember { mutableStateOf<KeyboxPoolRepository.Pool?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var applying by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    // 用户自带箱子单独一格：它不属于池子（不来自网络也不来自设备），
    // 但走完全相同的本地校验，应用后由 .keybox-user-managed 钉住。
    var custom by remember { mutableStateOf<KeyboxPoolRepository.Candidate?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    val successText = stringResource(R.string.keybox_pool_applied)
    val customSuccessText = stringResource(R.string.keybox_pool_import_applied)
    val failureText = stringResource(R.string.keybox_pool_apply_failed)
    val fetchFailureText = stringResource(R.string.keybox_pool_fetch_failed)
    val importFailedTemplate = stringResource(R.string.keybox_pool_import_failed)
    val importUnavailableText = stringResource(R.string.keybox_pool_import_unavailable)
    // R-06/R-07：gate 跳过原因在组合期取成字符串（避免在协程里用 LocalContext.getString，
    // 也不受配置变更后陈旧 Context 影响）。
    val gateLabels = mapOf(
        KeyboxGate.Skip.NO_ROOT to stringResource(R.string.keybox_web_gate_no_root),
        KeyboxGate.Skip.BOOT_LOCKED to stringResource(R.string.keybox_web_gate_boot),
        KeyboxGate.Skip.BOOT_SPOOF to stringResource(R.string.keybox_web_gate_spoof),
        KeyboxGate.Skip.GATE_UNKNOWN to stringResource(R.string.keybox_web_gate_unknown),
    )
    LaunchedEffect(Unit) {
        try {
            pool = KeyboxPoolRepository.fetch()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            status = fetchFailureText
        } finally { loading = false }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null && !applying && !importing) {
            importing = true
            scope.launch {
                try {
                    // 先落盘校验，再交给统一的 Apply 路径；选完文件不会立刻替换 live keybox。
                    val raw = readDocument(context, uri)
                    val imported = KeyboxPoolRepository.importLocal(raw, documentName(context, uri))
                    custom = imported
                    selected = imported.id
                    status = null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    status = importFailedTemplate.format(KeyboxPoolRepository.reasonText(error))
                } finally { importing = false }
            }
        }
    }
    val candidate = custom?.takeIf { it.id == selected }
        ?: pool?.candidates?.firstOrNull { it.id == selected }
    XDialog(show = true, onDismissRequest = { if (!applying) onDismiss() }) {
        XDialogTitle(text = stringResource(R.string.keybox_pool_title))
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp)
                .verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(stringResource(R.string.keybox_pool_limits), fontSize = Xc.type.sub)
            // 计数只算池子：自带箱子单独一行，混进来会出现「11 / 10」。
            Text(if (loading) stringResource(R.string.keybox_pool_loading)
                else stringResource(R.string.keybox_pool_count, pool?.candidates?.size ?: 0))
            custom?.let { item ->
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clickable(enabled = !applying) { selected = item.id; status = null }
                        .padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(stringResource(R.string.keybox_pool_row,
                        if (selected == item.id) "[x]" else "[ ]", item.id.take(12), item.keyCount))
                    Text(stringResource(R.string.keybox_pool_import_source, item.sourceUrl), fontSize = Xc.type.sub)
                    Text(stringResource(R.string.keybox_pool_window,
                        poolTime(item.validFrom), poolTime(item.expiresAt)), fontSize = Xc.type.caption)
                    Text(stringResource(R.string.keybox_pool_checked), fontSize = Xc.type.caption)
                }
            }
            pool?.candidates?.forEach { item ->
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clickable(enabled = !applying) { selected = item.id; status = null }
                        .padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(stringResource(R.string.keybox_pool_row,
                        if (selected == item.id) "[x]" else "[ ]", item.id.take(12), item.keyCount))
                    Text(item.source, fontSize = Xc.type.sub)
                    Text(item.sourceUrl, fontSize = Xc.type.nav)
                    Text(stringResource(R.string.keybox_pool_fetched, poolTime(item.fetchedAt)), fontSize = Xc.type.caption)
                    Text(stringResource(R.string.keybox_pool_modified,
                        item.sourceModifiedAt ?: stringResource(R.string.keybox_pool_unknown)), fontSize = Xc.type.caption)
                    Text(stringResource(R.string.keybox_pool_window,
                        poolTime(item.validFrom), poolTime(item.expiresAt)), fontSize = Xc.type.caption)
                    Text(stringResource(R.string.keybox_pool_checked), fontSize = Xc.type.caption)
                }
            }
            pool?.notices?.forEach { Text(it, fontSize = Xc.type.caption) }
            status?.let { Text(it, fontSize = Xc.type.sub) }
            TextButton(
                text = stringResource(if (importing) R.string.keybox_pool_importing else R.string.keybox_pool_import),
                enabled = !applying && !importing,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    // 没有文档选择器的精简 ROM 会抛 ActivityNotFoundException，
                    // 那是同步异常，不接就是一次闪退。
                    try {
                        importLauncher.launch(arrayOf("*/*"))
                    } catch (_: Exception) {
                        status = importUnavailableText
                    }
                },
            )
            Text(stringResource(R.string.keybox_pool_import_hint), fontSize = Xc.type.caption)
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(
                text = stringResource(R.string.keybox_pool_close), enabled = !applying,
                onClick = onDismiss, modifier = Modifier.weight(1f),
            )
            TextButton(
                text = stringResource(if (applying) R.string.keybox_pool_applying else R.string.keybox_pool_apply),
                enabled = !loading && !applying && candidate != null,
                modifier = Modifier.weight(1f),
                onClick = {
                    val chosen = candidate ?: return@TextButton
                    applying = true
                    scope.launch {
                        try {
                            // R-06/R-07：手动从池子里应用同样必须通过真实 boot gate
                            // （`.boot_gate` + boot_id）；被拦下时直接展示固定跳过原因，
                            // 不再像旧 checkManual 那样绕过 boot 锁。
                            val skip = KeyboxGate.check()
                            status = if (skip != KeyboxGate.Skip.NONE) {
                                gateLabels[skip] ?: failureText
                            } else if (KeyboxPoolRepository.apply(context, chosen)) {
                                // 自带箱子必须钉住：只写 user-managed 标记，不给自动更新授权。
                                if (custom?.id == chosen.id) {
                                    KeyboxAutoUpdater.onCustomImport(context, chosen.id)
                                    customSuccessText
                                } else {
                                    KeyboxAutoUpdater.onManualApply(context, chosen.id)
                                    successText
                                }
                            } else {
                                failureText
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            status = failureText
                        } finally { applying = false }
                    }
                },
            )
        }
    }
}

/** 文件名只用于展示，任何异常都退回固定值。 */
private fun documentName(context: Context, uri: Uri): String = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor -> if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null }
}.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.take(96) ?: "keybox.xml"

/** 读取选择的文件，超过 [KeyboxPoolRepository.MAX_BYTES] 立刻停下，不把大文件读进内存。 */
private fun readDocument(context: Context, uri: Uri): ByteArray {
    val input = context.contentResolver.openInputStream(uri) ?: error("document unreadable")
    return input.use { stream ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
            if (out.size() > KeyboxPoolRepository.MAX_BYTES) error("document too large")
        }
        out.toByteArray()
    }
}

private fun poolTime(value: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(value))
