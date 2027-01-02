package me.weishu.kernelsu.ui.theme

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontFamily
import androidx.core.content.edit
import me.weishu.kernelsu.ksuApp

/** 轻量的本机字体预设；主题包中的自定义字体始终优先于这些本机预设。 */
object ThemeFonts {
    data class Preset(val id: String, val label: String, val preview: String, val family: FontFamily)

    private const val PREFS = "theme_fonts"
    private const val KEY_ID = "preset"

    val presets = listOf(
        Preset("sans", "Sans", "Aa 字体 123", FontFamily.SansSerif),
        Preset("serif", "Serif", "Aa 字体 123", FontFamily.Serif),
        Preset("mono", "Monospace", "Aa 字体 123", FontFamily.Monospace),
        Preset("cursive", "Cursive", "Aa 字体 123", FontFamily.Cursive),
    )

    var selectedId by mutableStateOf(ksuApp.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getString(KEY_ID, "system").orEmpty())
        private set

    fun select(id: String) {
        selectedId = if (id == "system" || presets.any { it.id == id }) id else "system"
        ksuApp.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putString(KEY_ID, selectedId) }
    }

    fun familyOf(preset: Preset): FontFamily = preset.family

    val current: FontFamily?
        @Composable get() = presets.firstOrNull { it.id == selectedId }?.family
}
