package me.weishu.kernelsu.ui.screen.theme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.R
import me.weishu.kernelsu.data.theme.ThemeCodec
import me.weishu.kernelsu.ui.component.dialog.XDialog
import me.weishu.kernelsu.ui.component.dialog.XDialogTitle
import me.weishu.kernelsu.ui.component.miuix.EditText
import me.weishu.kernelsu.ui.design.panel.Xc8DialogAction
import me.weishu.kernelsu.ui.design.panel.Xc8Panel
import me.weishu.kernelsu.ui.design.token.Xc
import me.weishu.kernelsu.ui.screen.home.ModeBadge
import me.weishu.kernelsu.ui.screen.home.ModeBadgeStyle
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import kotlin.math.roundToInt

/** 模式牌完整编辑器；LKM/GKI/KernelPatch 仍由系统状态生成。 */
@Composable
fun ThemeModeBadgeEditorDialog(
    show: Boolean,
    state: ThemeUiState,
    actions: ThemeActions,
    onDismiss: () -> Unit,
) {
    val spec = state.editor.spec ?: return
    val badge = spec.modeBadge ?: ThemeCodec.ModeBadgeSpec()
    var prefix by remember(badge.prefix) { mutableStateOf(badge.prefix) }
    var suffix by remember(badge.suffix) { mutableStateOf(badge.suffix) }
    var colorText by remember { mutableStateOf(badge.textColor.orEmpty()) }
    var colorError by remember { mutableStateOf(false) }
    val previewColor = ThemeCodec.parseColor(colorText)
    val preview = ModeBadgeStyle(
        prefix = prefix,
        suffix = suffix,
        textColor = previewColor,
        bgUri = state.editor.pendingBadgeImage,
        fontPath = state.editor.pendingBadgeFont,
        dim = badge.dim,
        blur = badge.blur,
    )
    XDialog(show = show, onDismissRequest = onDismiss) {
        XDialogTitle(
            text = stringResource(R.string.theme_editor_badge_title),
            summary = stringResource(R.string.theme_editor_badge_hint),
        )
        Xc8Panel(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
            Box(modifier = Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                ModeBadge(keyword = "GKI", style = preview)
            }
        }
        TextField(
            value = prefix,
            onValueChange = { prefix = ThemeCodec.sanitizeBadgeText(it); actions.onEditBadge(prefix, null, null) },
            label = stringResource(R.string.theme_editor_badge_prefix),
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            singleLine = true,
        )
        TextField(
            value = suffix,
            onValueChange = { suffix = ThemeCodec.sanitizeBadgeText(it); actions.onEditBadge(null, suffix, null) },
            label = stringResource(R.string.theme_editor_badge_suffix),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            singleLine = true,
        )
        TextField(
            value = colorText,
            onValueChange = { colorText = it.trim(); colorError = false },
            label = stringResource(R.string.theme_editor_badge_color),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            singleLine = true,
        )
        if (colorError) {
            Text(text = stringResource(R.string.theme_editor_color_invalid), color = Xc.colors.danger, fontSize = Xc.type.caption)
        }
        Text(text = stringResource(R.string.theme_editor_badge_image), color = Xc.colors.textSecondary, fontSize = Xc.type.sub,
            modifier = Modifier.padding(top = 12.dp))
        Text(text = state.editor.badgeImageLabel ?: stringResource(R.string.theme_editor_badge_not_set),
            color = Xc.colors.text, fontSize = Xc.type.sub, modifier = Modifier.padding(top = 4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
            TextButton(text = stringResource(R.string.theme_editor_badge_choose_image), onClick = actions.onPickBadgeImage,
                enabled = !state.busy, modifier = Modifier.weight(1f))
            TextButton(text = stringResource(R.string.theme_editor_badge_clear), onClick = actions.onClearBadgeImage,
                enabled = !state.busy && badge.image != null, modifier = Modifier.weight(1f))
        }
        Text(text = stringResource(R.string.theme_editor_badge_font), color = Xc.colors.textSecondary, fontSize = Xc.type.sub,
            modifier = Modifier.padding(top = 8.dp))
        Text(text = state.editor.badgeFontLabel ?: stringResource(R.string.theme_editor_badge_not_set),
            color = Xc.colors.text, fontSize = Xc.type.sub, modifier = Modifier.padding(top = 4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
            TextButton(text = stringResource(R.string.theme_editor_font_pick), onClick = actions.onPickBadgeFont,
                enabled = !state.busy, modifier = Modifier.weight(1f))
            TextButton(text = stringResource(R.string.theme_editor_badge_clear), onClick = actions.onClearBadgeFont,
                enabled = !state.busy && badge.font != null, modifier = Modifier.weight(1f))
        }
        BadgeStepper(stringResource(R.string.theme_editor_badge_dim), "${(badge.dim * 100).roundToInt()}%",
            decreaseEnabled = badge.dim > 0f, increaseEnabled = badge.dim < 0.75f,
            onDecrease = { actions.onSetBadgeNumber("dim", -1) }, onIncrease = { actions.onSetBadgeNumber("dim", 1) })
        BadgeStepper(stringResource(R.string.theme_editor_badge_blur), "${badge.blur.roundToInt()} dp",
            decreaseEnabled = badge.blur > 0f, increaseEnabled = badge.blur < 16f,
            onDecrease = { actions.onSetBadgeNumber("blur", -1) }, onIncrease = { actions.onSetBadgeNumber("blur", 1) })
        Row(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
            Xc8DialogAction(text = stringResource(android.R.string.cancel), color = Xc.colors.textSecondary,
                modifier = Modifier.weight(1f), onClick = onDismiss)
            Xc8DialogAction(text = stringResource(R.string.confirm), color = Xc.colors.accent,
                modifier = Modifier.weight(1f), onClick = {
                    val normalized = if (colorText.isBlank()) null else {
                        val value = colorText.removePrefix("#")
                        when (value.length) {
                            3 -> "#" + value.flatMap { listOf(it, it) }.joinToString("")
                            4 -> "#" + value.flatMap { listOf(it, it) }.joinToString("")
                            else -> "#$value"
                        }
                    }
                    if (ThemeCodec.parseColor(normalized) == null && normalized != null) {
                        colorError = true
                    } else {
                        actions.onEditBadge(null, null, normalized)
                        onDismiss()
                    }
                })
        }
    }
}

@Composable
private fun BadgeStepper(
    title: String,
    value: String,
    decreaseEnabled: Boolean,
    increaseEnabled: Boolean,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = Xc.colors.text)
            Text(text = value, color = Xc.colors.textSecondary, fontSize = Xc.type.caption)
        }
        IconButton(onClick = onDecrease, enabled = decreaseEnabled) { Icon(Icons.Rounded.Remove, null) }
        IconButton(onClick = onIncrease, enabled = increaseEnabled) { Icon(Icons.Rounded.Add, null) }
    }
}
