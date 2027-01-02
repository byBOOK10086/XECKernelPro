package me.weishu.kernelsu.ui.screen.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.component.dialog.XDialog
import me.weishu.kernelsu.ui.component.dialog.XDialogTitle
import me.weishu.kernelsu.ui.design.panel.Xc8DialogAction
import me.weishu.kernelsu.ui.theme.ThemeFonts
import me.weishu.kernelsu.ui.design.token.Xc
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults

/** 全局字体选择器。选择立即更新主题草稿，最后仍需在编辑器中保存主题。 */
@Composable
fun ThemeFontEditorDialog(
    show: Boolean,
    state: ThemeUiState,
    actions: ThemeActions,
    onDismiss: () -> Unit,
) {
    val spec = state.editor.spec ?: return
    val custom = spec.globalFont != null
    val selectedId = ThemeFonts.selectedId
    XDialog(show = show, onDismissRequest = onDismiss) {
        XDialogTitle(
            text = stringResource(R.string.theme_editor_font_title),
            summary = stringResource(R.string.theme_editor_font_hint),
        )
        TextButton(
            text = stringResource(R.string.theme_editor_font_pick),
            onClick = actions.onPickFont,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            colors = ButtonDefaults.textButtonColorsPrimary(),
        )
        if (custom) {
            Text(
                text = stringResource(R.string.theme_editor_font_custom_selected, state.editor.fontLabel.orEmpty()),
                color = Xc.colors.accent,
                fontSize = Xc.type.caption,
                modifier = Modifier.padding(top = 8.dp),
            )
            TextButton(
                text = stringResource(R.string.theme_editor_font_clear),
                onClick = actions.onClearFont,
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(text = stringResource(R.string.theme_editor_font_presets), color = Xc.colors.textSecondary, fontSize = Xc.type.sub)
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).padding(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item(key = "default") {
                FontChoice(
                    name = stringResource(R.string.theme_editor_font_default),
                    preview = "Aa 字体 123",
                    selected = !custom && selectedId == "system",
                    onClick = { actions.onClearFont(); ThemeFonts.select("system") },
                )
            }
            items(ThemeFonts.presets, key = { it.id }) { font ->
                FontChoice(
                    name = font.label,
                    preview = font.preview,
                    family = ThemeFonts.familyOf(font),
                    selected = !custom && selectedId == font.id,
                    onClick = { actions.onClearFont(); ThemeFonts.select(font.id) },
                    modifier = Modifier.animateItem(),
                )
            }
        }
        Text(
            text = stringResource(R.string.theme_editor_font_preset_note),
            color = Xc.colors.textMuted,
            fontSize = Xc.type.nav,
            modifier = Modifier.padding(top = 8.dp),
        )
        Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Xc8DialogAction(
                text = stringResource(R.string.close),
                color = Xc.colors.accent,
                modifier = Modifier.weight(1f),
                onClick = onDismiss,
            )
        }
    }
}

@Composable
private fun FontChoice(
    name: String,
    preview: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    family: FontFamily? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(Xc.shapes.md)
            .background(if (selected) Xc.colors.accentSoft else Xc.colors.surfaceMuted)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (selected) Xc.colors.accent else Xc.colors.textMuted,
        )
        Column(modifier = Modifier.padding(start = 10.dp)) {
            Text(text = name, color = Xc.colors.text, fontWeight = FontWeight.Medium, fontSize = Xc.type.sub)
            Text(
                text = preview,
                color = Xc.colors.textSecondary,
                fontFamily = family,
                fontSize = Xc.type.body,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
    }
}
