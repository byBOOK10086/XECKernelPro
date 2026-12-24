package me.weishu.kernelsu.ui.screen.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeveloperBoard
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.VolunteerActivism
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.R
import me.weishu.kernelsu.data.home.HomeCanvasAppearance
import me.weishu.kernelsu.data.home.HomeCanvasDraft
import me.weishu.kernelsu.data.home.HomeCanvasWidget
import me.weishu.kernelsu.data.home.HomeCanvasWidgetType
import me.weishu.kernelsu.ui.design.token.LocalXcColors
import me.weishu.kernelsu.ui.design.token.Xc
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.ui.res.stringResource

/**
 * Shared surface for the editor preview and the applied custom home. Style values are data-only
 * overrides; absence means inherit the active application theme.
 */
@Composable
fun HomeCanvasCard(
    widget: HomeCanvasWidget,
    modifier: Modifier = Modifier,
    statusSurface: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val appearance = widget.appearance
    val fallback = if (statusSurface) Xc.colors.successTint else Xc.surface
    val requested = appearance.backgroundArgb?.let { Color(it.toInt()) }
    val background = requested?.compositeOver(Xc.colors.surface) ?: fallback
    val isLight = background.luminance() > 0.48f
    val themedColors = Xc.colors.copy(
        text = if (isLight) Xc.colors.text else Color.White,
        textSecondary = if (isLight) Xc.colors.textSecondary else Color.White.copy(alpha = 0.82f),
        textMuted = if (isLight) Xc.colors.textMuted else Color.White.copy(alpha = 0.68f),
        glassRim = if (appearance.borderDp > 0) {
            appearance.borderArgb?.let { Color(it.toInt()) } ?: Xc.colors.glassRim
        } else Xc.colors.glassRim,
    )
    val shape = RoundedCornerShape(appearance.cornerDp.dp)
    CompositionLocalProvider(LocalXcColors provides themedColors) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                // 最小高度：0 = 跟随内容；给"尺寸"一个可调的抓手。
                .heightIn(min = appearance.minHeightDp.dp)
                .clip(shape)
                .background(background)
                .then(
                    if (appearance.borderDp > 0) {
                        Modifier.border(
                            appearance.borderDp.dp,
                            appearance.borderArgb?.let { Color(it.toInt()) } ?: Xc.colors.glassRim,
                            shape,
                        )
                    } else Modifier
                )
                .padding(appearance.paddingDp.dp),
            content = content,
        )
    }
}

/** Editor's concrete miniature of a real widget type, using production labels and theme colors. */
@Composable
fun HomeCanvasSampleCard(widget: HomeCanvasWidget, modifier: Modifier = Modifier) {
    HomeCanvasCard(
        widget = widget,
        modifier = modifier,
        statusSurface = widget.type == HomeCanvasWidgetType.STATUS,
    ) {
        when (widget.type) {
            HomeCanvasWidgetType.STATUS -> {
                Text(
                    stringResource(R.string.home_canvas_sample_ready),
                    color = Xc.colors.success,
                    fontSize = 11.sp,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.home_hero_running),
                    color = Xc.colors.text,
                    style = Xc.typography.title,
                )
                Text(
                    "LKM · SELinux Enforcing",
                    color = Xc.colors.textSecondary,
                    fontSize = 11.sp,
                )
            }

            HomeCanvasWidgetType.STATS -> Row(horizontalArrangement = Arrangement.SpaceBetween) {
                SampleStat(stringResource(R.string.home_stat_kernel), "6.12.23")
                SampleStat(stringResource(R.string.home_stat_manager), "31461")
                SampleStat(stringResource(R.string.home_stat_superuser), "8")
            }

            HomeCanvasWidgetType.DEVICE -> {
                SampleRow(Icons.Rounded.DeveloperBoard, stringResource(R.string.home_kernel), "6.12.23")
                SampleRow(Icons.Rounded.Info, stringResource(R.string.home_device_model), stringResource(R.string.home_canvas_sample_device))
            }

            HomeCanvasWidgetType.SECURITY -> {
                SampleRow(Icons.Rounded.Security, stringResource(R.string.home_selinux_status), stringResource(R.string.selinux_status_enforcing))
                SampleRow(Icons.Rounded.Security, stringResource(R.string.home8_boot_state), stringResource(R.string.home8_tag_stable))
            }

            HomeCanvasWidgetType.MODULES ->
                SampleRow(Icons.Rounded.Extension, stringResource(R.string.home_canvas_widget_modules), stringResource(R.string.home_canvas_sample_modules))

            HomeCanvasWidgetType.SUPPORT ->
                SampleRow(Icons.Rounded.VolunteerActivism, stringResource(R.string.home_support_title), stringResource(R.string.home_learn_kernelsu))
        }
    }
}

@Composable
private fun SampleStat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = Xc.colors.text, style = Xc.typography.title)
        Text(label, color = Xc.colors.textMuted, fontSize = 10.sp)
    }
}

@Composable
private fun SampleRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = Xc.colors.accent)
        }
        Text(title, color = Xc.colors.text, modifier = Modifier.weight(1f), fontSize = 12.sp)
        Text(value, color = Xc.colors.textSecondary, fontSize = 11.sp)
    }
}

/**
 * 画布布局：单列时就是一列卡片（与旧版逐像素一致）；双列时按每张卡的 [HomeCanvasAppearance.span]
 * 折行 —— 半宽卡两两成行，整行卡独占一行，行尾不满时补空白。
 *
 * 首页与编辑器预览共用这一份，保证"预览里看到的"和"应用后的"是同一个排版。
 */
@Composable
fun HomeCanvasLayout(
    draft: HomeCanvasDraft,
    modifier: Modifier = Modifier,
    itemContent: @Composable (HomeCanvasWidget, Modifier) -> Unit,
) {
    val spacing = draft.spacingDp.dp
    if (draft.columns <= 1) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(spacing)) {
            draft.widgets.forEach { widget -> itemContent(widget, Modifier.fillMaxWidth()) }
        }
        return
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(spacing)) {
        canvasRows(draft).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(spacing)) {
                row.forEach { widget ->
                    itemContent(widget, Modifier.weight(widget.appearance.span.coerceIn(1, 2).toFloat()))
                }
                val used = row.sumOf { it.appearance.span.coerceIn(1, 2) }
                if (used < draft.columns) {
                    Spacer(Modifier.weight((draft.columns - used).toFloat()))
                }
            }
        }
    }
}

/** 按 span 折行：放不下就换行，整行卡独占。 */
private fun canvasRows(draft: HomeCanvasDraft): List<List<HomeCanvasWidget>> {
    val rows = mutableListOf<MutableList<HomeCanvasWidget>>()
    var current = mutableListOf<HomeCanvasWidget>()
    var used = 0
    draft.widgets.forEach { widget ->
        val span = widget.appearance.span.coerceIn(1, draft.columns)
        if (used + span > draft.columns && current.isNotEmpty()) {
            rows += current
            current = mutableListOf()
            used = 0
        }
        current += widget
        used += span
    }
    if (current.isNotEmpty()) rows += current
    return rows
}
