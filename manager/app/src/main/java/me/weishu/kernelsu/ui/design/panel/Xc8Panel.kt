package me.weishu.kernelsu.ui.design.panel

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.ui.design.glass.xGlassBody
import me.weishu.kernelsu.ui.design.glass.xTranslucentPlate
import me.weishu.kernelsu.ui.design.clear.LocalWallpaperBackdrop
import me.weishu.kernelsu.ui.design.clear.LocalFrostPanel
import me.weishu.kernelsu.ui.design.glass.XGlassSurface
import me.weishu.kernelsu.ui.design.token.Xc
import me.weishu.kernelsu.ui.design.token.XcBlockBackground
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

/** MIUI 8 面板族。 */

private val RowPaddingH = 16.dp
private val RowPaddingV = 12.dp

/** 行首裸图标的边长（设计稿 `clamp(18px,5.25cqw,22px)`）。 */
private val RowIconSize = 20.dp

/** 裸图标与标题之间的间隔（设计稿 `clamp(9px,3.1cqw,14px)`）。 */
private val RowIconGap = 12.dp

/** 分隔线起点 = 行内边距 + 图标间隔 + 图标宽：图标正下方不画线。 */
private val RowDividerInset = RowPaddingH + RowIconGap + RowIconSize

/** V3 面板圆角。 */
private val PanelCorner = 20.dp

/** 分组标题。 */
@Composable
fun Xc8SectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.3.sp,
            color = Xc.colors.text,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}

/**
 * 分组面板。
 *
 * 三档外观，按"背后有没有可采样的壁纸"决定，而不是按开关决定：
 *  * 首页且壁纸采样源可用 → V3 柔雾玻璃（[XGlassSurface]）：低折射、弱边缘、大半透覆色；
 *  * 其余页面或采样源不可用 → 原来的纸质面板（半透明档走玻璃板，不透明档走实色 + 发丝线）。
 *
 * 首页那档由 [LocalFrostPanel] 开闸：只有 `HomeScreen` 的 MIUI 首页子树把它 provide 成
 * `true` 并同时把根层的 [LocalHomeBackdrop] 接进 [LocalWallpaperBackdrop]。
 * Suki 层与其它页面的这个开关是 `false`，面板保持原样。
 */
@Composable
fun Xc8Panel(
    modifier: Modifier = Modifier,
    block: XcBlockBackground? = null,
    /**
     * 画在面板**内部**顶部的分组标题。
     *
     * V3 的分组标题是面板的一部分（设计稿 `.group h2` 在 `.group` 里），不是面板外面的一条小字。
     * 其它页面传 null 保持原样。
     */
    title: String? = null,
    /** 标题右侧的动作（刷新入口等）。只在 [title] 非空时画。 */
    titleTrailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(PanelCorner)
    val home = LocalFrostPanel.current
    if (home && Xc.surfaceAlpha == 0f) {
        // 零填充时不绘制局部折射、投影或内高光，保留分组边界和触摸区域。
        Column(
            modifier = modifier.fillMaxWidth().clip(shape).border(1.dp, Xc.maskRim, shape),
            content = {
                if (title != null) Xc8PanelTitle(title, titleTrailing)
                content()
            },
        )
        return
    }
    val frost = if (home) LocalWallpaperBackdrop.current else null
    if (frost != null) {
        // V3 的材料参数刻意不走主题倍率：XcGlass.Default 的 blur/refraction/rim 全是 0
        // （MIUI 8 就是"没有玻璃"那一档），乘出来会是全透明，等于面板消失。
        // 但「组件透明 / 背景板透明度」必须继续生效：那两个开关下发的就是 surfaceAlpha，
        // 拉到 0 时用户要的是"只剩描边与文字"，不能被一层写死的 0.68 白盖回去。
        val bodyAlpha = (if (Xc.colors.isDark) 0.55f else 0.68f) * Xc.surfaceAlpha
        XGlassSurface(
            backdrop = frost,
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            tint = Xc.colors.surface.copy(alpha = bodyAlpha),
            blurRadius = 7.dp,
            // 折射半径只给 14dp：V3 的观感来自"大范围柔化 + 极弱边缘"，
            // 参考稿里没有一条能被指认出来的弯折边。
            refraction = 14.dp,
            rimColor = Color.White.copy(alpha = if (Xc.colors.isDark) 0.14f else 0.34f),
            block = block,
        ) {
            Column {
                if (title != null) Xc8PanelTitle(title, titleTrailing)
                content()
            }
        }
        return
    }
    val translucent = Xc.surfaceAlpha < 0.999f
    val container = if (translucent) {
        // 半透明档走「玻璃板」画法（纵向渐变 + 顶内侧高光 + 外投影 + 1dp 亮边）。
        // 以前只有一层平涂底色 + 描边，压在壁纸上是一块没有厚度的雾，页面看着很空。
        modifier
            .fillMaxWidth()
            .xTranslucentPlate(shape)
    } else {
        modifier
            .fillMaxWidth()
            .xGlassBody(backdrop = null, shape = shape, block = block)
    }
    Column(modifier = container) {
        if (title != null) Xc8PanelTitle(title, titleTrailing)
        content()
    }
}

/**
 * 面板内置标题（V3：标题属于面板）。
 *
 * 高度与字号取设计稿的 `--title-height` / `clamp(14.8px,4.25cqw,18px)`。
 */
@Composable
private fun Xc8PanelTitle(text: String, trailing: (@Composable () -> Unit)?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .padding(horizontal = RowPaddingH),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.3.sp,
            color = Xc.colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}

/**
 * 面板里的一行。
 *
 * [onClick] 为 null 时不可点；不为 null 时按下整行转淡。
 */
@Composable
fun Xc8Row(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: ImageVector? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
    onClick: (() -> Unit)? = null,
    titleColor: Color = Xc.colors.text,
    enabled: Boolean = true,
    /** 分隔线起点内缩（像素）。默认从图标之后开始；第一行传 0 或用 [divider] = false 关掉。 */
    divider: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val rim = Xc.maskRim
    val clickable = onClick != null && enabled
    // 半透明档里行不再自己铺底：面板的玻璃板已经提供了体积，行再叠一层同色
    // 半透明只会把行变成比面板更实的一块块色斑（也就是"看着很空又很乱"的来源）。
    val onFrost = LocalFrostPanel.current && LocalWallpaperBackdrop.current != null
    val rowIdle = if (onFrost || Xc.surfaceAlpha < 0.999f) Color.Transparent else Xc.surface
    // 板面变实之后，行与行之间需要一条真正看得见的分隔线，否则分组又散了。
    val rowDivider = if (Xc.surfaceAlpha < 0.999f) rim.copy(alpha = 0.55f) else rim
    val background by animateColorAsState(
        targetValue = if (pressed && clickable) Xc.surfaceMuted else rowIdle,
        animationSpec = tween(Xc8Motion.press),
        label = "xc8RowBg",
    )
    val effectiveTitleColor = if (enabled) titleColor else Xc.colors.textMuted
    val subtitleColor = if (enabled) Xc.colors.textSecondary else Xc.colors.textMuted
    val rowReduced = me.weishu.kernelsu.ui.design.token.LocalXcReducedMotion.current
    val rowScale by animateFloatAsState(
        targetValue = if (pressed && clickable && !rowReduced) 0.98f else 1f,
        animationSpec = tween(Xc8Motion.press),
        label = "xc8RowScale",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = rowScale
                scaleY = rowScale
            }
            .background(background)
            .then(
                if (!divider) {
                    Modifier
                } else {
                    Modifier.drawBehind {
                        // 设计稿：分隔线从图标后开始（左 16 + gap + icon），右侧留 16。
                        val hasLeading = leadingContent != null || leading != null
                        val start = if (hasLeading) RowDividerInset.toPx() else RowPaddingH.toPx()
                        drawLine(
                            color = rowDivider,
                            start = Offset(start, 0f),
                            end = Offset(size.width - RowPaddingH.toPx(), 0f),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }
                },
            )
            .then(
                if (!clickable) {
                    Modifier
                } else {
                    Modifier.clickable(
                        interactionSource = interaction,
                        indication = null,
                        onClick = { onClick?.invoke() },
                    )
                }
            )
            .padding(horizontal = RowPaddingH, vertical = RowPaddingV),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingContent != null) {
            leadingContent()
            Spacer(Modifier.width(RowIconGap))
        } else if (leading != null) {
            // V3：裸线性图标，没有橙色方块。
            Icon(
                imageVector = leading,
                contentDescription = null,
                tint = if (enabled) Xc.colors.textSecondary else Xc.colors.textMuted,
                modifier = Modifier.size(RowIconSize),
            )
            Spacer(Modifier.width(RowIconGap))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                lineHeight = 22.sp,
                color = effectiveTitleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = subtitleColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        // 插槽恒在：`trailing = {}` 的宽度是 0，只多出 10dp 的前导间隔，
        // 在标题用了 weight(1f) 的行里看不出来；反过来给它开一个"有没有插槽"
        // 的布尔参数，会让每个调用点都要解释一次自己要不要，得不偿失。
        Spacer(Modifier.width(10.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            content = trailing,
        )
    }
}

/** 行右侧的值文本。 */
@Composable
fun Xc8Value(text: String, modifier: Modifier = Modifier, tint: Color = Xc.colors.textSecondary) {
    Text(
        text = text,
        modifier = modifier,
        fontSize = 15.sp,
        color = tint,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** 行右侧的 `›`。 */
@Composable
fun Xc8Chevron(modifier: Modifier = Modifier) {
    Icon(
        imageVector = Icons.Rounded.ChevronRight,
        contentDescription = null,
        tint = Xc.colors.textMuted,
        modifier = modifier.size(18.dp),
    )
}

/** 标签色调。语义色只用于"状态"，不用于装饰。 */
enum class Xc8Tone { Neutral, Accent, Success, Warning, Danger }

/** 小标签（`稳定` / `已启用` / `未启用`）。 */
@Composable
fun Xc8Tag(text: String, modifier: Modifier = Modifier, tone: Xc8Tone = Xc8Tone.Neutral) {
    val background = when (tone) {
        Xc8Tone.Neutral -> Xc.colors.glassRim
        Xc8Tone.Accent -> Xc.colors.accentSoft
        Xc8Tone.Success -> Xc.colors.successTint
        Xc8Tone.Warning -> Xc.colors.warningTint
        Xc8Tone.Danger -> Xc.colors.dangerTint
    }
    val foreground = when (tone) {
        Xc8Tone.Neutral -> Xc.colors.textSecondary
        Xc8Tone.Accent -> Xc.colors.accent
        Xc8Tone.Success -> Xc.colors.onSuccessTint
        Xc8Tone.Warning -> Xc.colors.onWarningTint
        Xc8Tone.Danger -> Xc.colors.onDangerTint
    }
    Text(
        text = text,
        modifier = modifier
            .clip(Xc.shapes.xs)
            .background(background)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        fontSize = 12.sp,
        color = foreground,
        maxLines = 1,
    )
}

/**
 * 面板底部的说明行（浅灰小字，不带分隔线）。
 *
 * 单独开一个而不是复用 [Xc8Row]：说明文字没有可点区域，套进行高会造成
 * "看着能点却点不动"。
 */
@Composable
fun Xc8Note(text: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Xc.surface),
    ) {
        Text(
            text = text,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            color = Xc.colors.textMuted,
            modifier = Modifier.padding(start = RowPaddingH, end = RowPaddingH, top = 2.dp, bottom = 10.dp),
        )
    }
}

/** 面板里的竖排键值格（模式卡的四格详情）。 */
@Composable
fun Xc8KeyValueCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier.padding(horizontal = RowPaddingH, vertical = 9.dp)) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = Xc.colors.textMuted,
            maxLines = 1,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = Xc.colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * MIUI 8 的方角按钮：32dp 高、4dp 圆角、13sp。
 *
 * 按下态按原型处理：主按钮从强调橙压暗一档（`--accent-strong`），
 * 次按钮（描边款）底色转淡橙、文字与描边转橙。过渡 120ms，不缩放。
 */
@Composable
fun Xc8Button(
    text: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = Xc.shapes.sm
    val base = if (primary) Xc.colors.accent else Xc.surface
    val pressedBackground = when {
        primary -> xc8PressedColor(Xc.colors.accent)
        else -> Xc.colors.accentSoft
    }
    val background by animateColorAsState(
        targetValue = when {
            !enabled -> base.copy(alpha = 0.45f)
            pressed -> pressedBackground
            else -> base
        },
        animationSpec = tween(Xc8Motion.press),
        label = "xc8ButtonBg",
    )
    val contentColor = when {
        !enabled -> Xc.colors.textMuted
        primary -> Xc.colors.onAccent
        pressed -> Xc.colors.accent
        else -> Xc.colors.text
    }
    val borderColor = when {
        primary -> Color.Transparent
        pressed -> Xc.colors.accent
        else -> Xc.colors.glassRim
    }
    Box(
        modifier = modifier
            .height(32.dp)
            .clip(shape)
            .background(background)
            .border(1.dp, borderColor, shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, fontSize = 13.sp, color = contentColor, maxLines = 1)
    }
}

/**
 * 页头：小字提示（kicker）+ 大标题 + 一句说明 + 右侧操作区。
 *
 * 原型里它是"这一页在讲什么"的唯一说明位，所以三段都在面板**之外**：
 * 塞进面板会让第一块面板看起来像页头的一部分。
 */
@Composable
fun Xc8PageHeading(
    title: String,
    modifier: Modifier = Modifier,
    kicker: String? = null,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 3.dp, end = 3.dp, top = 6.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            if (kicker != null) {
                Text(text = kicker, fontSize = 12.sp, color = Xc.colors.textMuted, maxLines = 1)
                Spacer(Modifier.height(2.dp))
            }
            Text(
                text = title,
                fontSize = 24.sp,
                fontWeight = FontWeight.SemiBold,
                color = Xc.colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    color = Xc.colors.textSecondary,
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            content = actions,
        )
    }
}
