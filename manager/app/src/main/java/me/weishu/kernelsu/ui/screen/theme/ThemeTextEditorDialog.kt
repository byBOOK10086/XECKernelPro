package me.weishu.kernelsu.ui.screen.theme

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.R
import me.weishu.kernelsu.data.theme.ThemeText
import me.weishu.kernelsu.ui.component.dialog.XDialog
import me.weishu.kernelsu.ui.component.dialog.XDialogTitle
import me.weishu.kernelsu.ui.design.panel.Xc8DialogAction
import me.weishu.kernelsu.ui.design.token.Xc
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField

/** 单独的全屏内弹窗，避免搜索列表被外层主题编辑页滚动容器裁掉。 */
@Composable
fun ThemeTextEditorDialog(
    show: Boolean,
    state: ThemeUiState,
    actions: ThemeActions,
    onDismiss: () -> Unit,
) {
    val spec = state.editor.spec ?: return
    val context = LocalContext.current
    var catalog by remember { mutableStateOf(emptyList<ThemeText.Entry>()) }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<ThemeText.Entry?>(null) }
    var replacement by remember { mutableStateOf("") }
    LaunchedEffect(show) {
        if (show && catalog.isEmpty()) catalog = withContext(Dispatchers.IO) { ThemeText.catalog(context) }
    }
    XDialog(show = show, onDismissRequest = { if (selected != null) selected = null else onDismiss() }) {
        XDialogTitle(
            stringResource(R.string.theme_editor_text_title),
            stringResource(R.string.theme_editor_text_hint),
        )
        if (selected == null) {
            TextField(value = query, onValueChange = { query = it }, singleLine = true,
                label = stringResource(R.string.theme_editor_text_search), modifier = Modifier.fillMaxWidth())
            val filtered = remember(catalog, query, spec.textOverrides) {
                catalog.filter { query.isBlank() || it.original.contains(query, true) || it.key.contains(query, true) ||
                    spec.textOverrides[it.key]?.contains(query, true) == true }
                    .sortedByDescending { spec.textOverrides.containsKey(it.key) }
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp).padding(top = 8.dp)) {
                items(filtered, key = { it.key }) { entry ->
                    Column(Modifier.animateItem().fillMaxWidth().clickable {
                        selected = entry
                        replacement = spec.textOverrides[entry.key] ?: entry.original
                    }.padding(vertical = 10.dp)) {
                        Text(spec.textOverrides[entry.key] ?: entry.original, maxLines = 2)
                        Text(entry.key, style = Xc.typography.caption, color = Xc.colors.textMuted)
                    }
                }
            }
            Row(Modifier.fillMaxWidth()) {
                if (spec.textOverrides.isNotEmpty()) {
                    TextButton(stringResource(R.string.theme_editor_text_reset_all), enabled = !state.busy,
                        onClick = { spec.textOverrides.keys.forEach { actions.onSetText(it, null) } })
                }
                Xc8DialogAction(stringResource(R.string.close), color = Xc.colors.accent,
                    modifier = Modifier.weight(1f), onClick = onDismiss)
            }
        } else {
            selected?.let { entry ->
                Text(entry.key, style = Xc.typography.caption, color = Xc.colors.textMuted)
                Text(entry.original, style = Xc.typography.caption, maxLines = 4, modifier = Modifier.padding(top = 8.dp))
                TextField(value = replacement, onValueChange = { replacement = it.take(ThemeText.MAX_LENGTH) },
                    label = stringResource(R.string.theme_editor_text_replacement), modifier = Modifier.fillMaxWidth())
                val valid = replacement.isNotBlank() && ThemeText.compatible(entry.original, replacement)
                if (!valid) Text(stringResource(R.string.theme_editor_text_invalid), color = Xc.colors.danger)
                if (spec.textOverrides.containsKey(entry.key)) {
                    TextButton(stringResource(R.string.theme_editor_text_reset), enabled = !state.busy,
                        onClick = {
                            actions.onSetText(entry.key, null)
                            replacement = entry.original
                            selected = null
                        }, modifier = Modifier.fillMaxWidth())
                }
                Row(Modifier.fillMaxWidth()) {
                    Xc8DialogAction(stringResource(android.R.string.cancel), color = Xc.colors.textSecondary,
                        modifier = Modifier.weight(1f), onClick = { selected = null })
                    Xc8DialogAction(stringResource(R.string.confirm), color = Xc.colors.accent,
                        modifier = Modifier.weight(1f), onClick = {
                            if (valid && !state.busy) { actions.onSetText(entry.key, replacement); selected = null }
                        })
                }
            }
        }
    }
}
