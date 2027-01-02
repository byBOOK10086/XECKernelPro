package me.weishu.kernelsu.ui.screen.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeveloperBoard
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.VolunteerActivism
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.BuildConfig
import me.weishu.kernelsu.R
import me.weishu.kernelsu.data.home.HomeCanvasAppearance
import me.weishu.kernelsu.data.home.HomeCanvasDraft
import me.weishu.kernelsu.data.home.HomeCanvasWidget
import me.weishu.kernelsu.data.home.HomeCanvasWidgetType
import me.weishu.kernelsu.ui.design.panel.Xc8Chevron
import me.weishu.kernelsu.ui.design.panel.Xc8Panel
import me.weishu.kernelsu.ui.design.panel.Xc8Row
import me.weishu.kernelsu.ui.design.panel.Xc8Tag
import me.weishu.kernelsu.ui.design.panel.Xc8Tone
import me.weishu.kernelsu.ui.design.panel.Xc8Value
import me.weishu.kernelsu.ui.design.token.LocalXcColors
import me.weishu.kernelsu.ui.design.token.LocalXcGlass
import me.weishu.kernelsu.ui.design.token.Xc
import top.yukonga.miuix.kmp.basic.Text

internal fun HomeCanvasAppearance.backgroundColor(fallback: Color): Color =
    backgroundArgb?.let { Color(it.toInt()) } ?: fallback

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
    val background = appearance.backgroundColor(fallback)
    // 合成色只用来估算文字对比度；绘制时保留原始 alpha，包括全透明的 0。
    val isLight = background.compositeOver(Xc.colors.backdrop).luminance() > 0.48f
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

/** 与首页共用面板、行和标签；只展示样例值，不触发探测、导航或安装操作。 */
@Composable
fun HomeCanvasSampleCard(widget: HomeCanvasWidget, modifier: Modifier = Modifier) {
    // 与首页画布一致，让卡片决定底色，避免嵌套面板另铺一层不透明底。
    CompositionLocalProvider(LocalXcGlass provides LocalXcGlass.current.copy(surfaceAlpha = 0f)) {
        HomeCanvasCard(widget, modifier, statusSurface = widget.type == HomeCanvasWidgetType.STATUS) {
            when (widget.type) {
                HomeCanvasWidgetType.STATUS -> SampleStatus()
                HomeCanvasWidgetType.STATS -> SampleStats()
                HomeCanvasWidgetType.DEVICE -> Xc8Panel {
                    Xc8Row(
                        title = stringResource(R.string.home_kernel),
                        leading = Icons.Rounded.DeveloperBoard,
                        trailing = { Xc8Value("6.12.23") },
                    )
                    Xc8Row(
                        title = stringResource(R.string.home_tee_engine),
                        leading = Icons.Rounded.Security,
                        trailing = { Xc8Value(stringResource(R.string.home_tee_engine_unknown)) },
                    )
                    Xc8Row(
                        title = stringResource(R.string.home_device_model),
                        leading = Icons.Rounded.Smartphone,
                        trailing = { Xc8Value(stringResource(R.string.home_canvas_sample_device)) },
                    )
                }
                HomeCanvasWidgetType.SECURITY -> Xc8Panel {
                    Xc8Row(
                        title = stringResource(R.string.home_selinux_status),
                        leading = Icons.Rounded.Security,
                        trailing = { Xc8Tag(selinuxLabel("Enforcing"), tone = Xc8Tone.Success) },
                    )
                    Xc8Row(
                        title = stringResource(R.string.home_susfs_status),
                        leading = Icons.Rounded.Extension,
                        trailing = { Xc8Tag(stringResource(R.string.home8_tag_undetected)) },
                    )
                    Xc8Row(
                        title = stringResource(R.string.home_seccomp_status),
                        leading = Icons.Rounded.FilterList,
                        trailing = { Xc8Tag(seccompLabel(2), tone = Xc8Tone.Success) },
                    )
                    Xc8Row(
                        title = stringResource(R.string.home8_boot_state),
                        leading = Icons.Rounded.PowerSettingsNew,
                        trailing = { Xc8Tag(stringResource(R.string.home8_tag_stable), tone = Xc8Tone.Success) },
                    )
                }
                HomeCanvasWidgetType.MODULES -> Xc8Panel {
                    Xc8Row(
                        title = stringResource(R.string.home_stat_module_total),
                        leading = Icons.Rounded.Extension,
                        trailing = { Xc8Value("8"); Xc8Chevron() },
                    )
                    Xc8Row(
                        title = stringResource(R.string.home_stat_module_enabled),
                        leading = Icons.Rounded.CheckCircle,
                        trailing = { Xc8Value("6"); Xc8Chevron() },
                    )
                }
                HomeCanvasWidgetType.SUPPORT -> Xc8Panel {
                    Xc8Row(
                        title = stringResource(R.string.home_support_title),
                        subtitle = stringResource(R.string.home_support_content),
                        leading = Icons.Rounded.VolunteerActivism,
                        trailing = { Xc8Chevron() },
                    )
                    Xc8Row(
                        title = stringResource(R.string.home_learn_kernelsu),
                        subtitle = stringResource(R.string.home_click_to_learn_kernelsu),
                        leading = Icons.AutoMirrored.Rounded.MenuBook,
                        trailing = { Xc8Chevron() },
                    )
                }
            }
        }
    }
}

@Composable
private fun SampleStatus() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).background(Xc.colors.success, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(
            stringResource(R.string.home_hero_ready), color = Xc.colors.textMuted,
            fontSize = Xc.type.caption, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp,
        )
    }
    Spacer(Modifier.height(8.dp))
    Text(
        stringResource(R.string.home_hero_running), color = Xc.colors.text, style = Xc.typography.display,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
    Text(
        "LKM · SELinux ${selinuxLabel("Enforcing")}", color = Xc.colors.textSecondary,
        fontSize = Xc.type.sub, lineHeight = 18.sp, modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun SampleStats() {
    val slots by HomeStatStore.slots.collectAsState()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        slots.forEachIndexed { index, item ->
            if (index > 0) {
                Box(Modifier.padding(horizontal = 10.dp).size(1.dp, 32.dp).background(Xc.colors.glassRim))
            }
            val value = when (item) {
                HomeStatItem.KERNEL_VERSION -> HomeStatValue("6.12.23", true)
                HomeStatItem.MANAGER_VERSION -> HomeStatValue(BuildConfig.VERSION_CODE.toString(), true)
                HomeStatItem.SUPERUSER, HomeStatItem.MODULE_TOTAL -> HomeStatValue("8", true)
                HomeStatItem.MODULE_ENABLED -> HomeStatValue("6", true)
                HomeStatItem.SELINUX -> HomeStatValue(selinuxLabel("Enforcing"), false)
                HomeStatItem.SUSFS -> HomeStatValue(HOME_STAT_PLACEHOLDER, false)
                HomeStatItem.SECCOMP -> HomeStatValue(seccompLabel(2), false)
            }
            Column(Modifier.weight(1f).padding(start = 2.dp)) {
                Box(Modifier.height(30.dp), contentAlignment = Alignment.CenterStart) {
                    BasicText(
                        text = value.text,
                        style = TextStyle(
                            color = Xc.colors.text,
                            fontWeight = if (value.numeric) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        autoSize = TextAutoSize.StepBased(13.sp, if (value.numeric) 24.sp else 15.sp, 1.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(item.label), color = Xc.colors.textMuted, fontSize = Xc.type.sub,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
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
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val rows = canvasRows(draft, maxWidth.value, LocalDensity.current.fontScale)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing)) {
            rows.forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                    row.forEach { widget -> itemContent(widget, Modifier.weight(1f)) }
                    if (row.size == 1 && row.single().appearance.span == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** 可用宽度已扣除画布外边距。只调整本次排版，转屏后仍能还原用户选的半宽。 */
internal fun canvasRows(
    draft: HomeCanvasDraft,
    availableWidthDp: Float,
    fontScale: Float,
): List<List<HomeCanvasWidget>> {
    val halfWidth = (availableWidthDp - draft.spacingDp) / 2f
    val rows = mutableListOf<List<HomeCanvasWidget>>()
    var pending: HomeCanvasWidget? = null
    for (widget in draft.widgets) {
        val style = widget.appearance
        // 三格统计有两条带间距的分隔线，设备/安全行还要容纳图标和右值。
        // 小字体不能缩掉这些固定尺寸；大字体则预留更多空间。
        val minContentWidth = when (widget.type) {
            HomeCanvasWidgetType.STATS, HomeCanvasWidgetType.DEVICE, HomeCanvasWidgetType.SECURITY -> 240f
            HomeCanvasWidgetType.MODULES -> 184f
            HomeCanvasWidgetType.STATUS, HomeCanvasWidgetType.SUPPORT -> 152f
        }
        val half = draft.columns == 2 && style.span == 1 &&
            halfWidth - 2 * style.paddingDp >= minContentWidth * fontScale.coerceAtLeast(1f)
        if (!half) {
            if (pending != null) rows += listOf(pending)
            pending = null
            rows += listOf(if (style.span == 2) widget else widget.copy(appearance = style.copy(span = 2)))
        } else if (pending != null) {
            rows += listOf(pending, widget)
            pending = null
        } else {
            pending = widget
        }
    }
    if (pending != null) rows += listOf(pending)
    return rows
}
