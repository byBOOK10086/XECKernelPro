package me.weishu.kernelsu.ui.design.sukisu

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 第二 UI 界面层的令牌。
 *
 * 信息架构照 SukiSU Nova（极浅底、大圆角卡、一卡多行 + 内部分割线、大数字统计、
 * 浮动胶囊导航），色彩用我们自己的品牌色（暖灰底 + MIUI 橙 + 绿状态色）。
 *
 * **这一层没有黄色**：需要留意的东西用品牌橙（[SukiColors.accent] + [SukiColors.soft]），
 * 必须处理的用红（[SukiColors.danger]），正常用绿。之前那套琥珀色告警（`warn` / `warnTint`）
 * 在浅底上读起来就是一块黄，已经整组删掉，[SukiTone.Warn] 直接落到品牌橙上。
 *
 * 与 [me.weishu.kernelsu.ui.design.token.XcColors] 的关系：**并行**，不是覆盖。
 * 现有那套是「深色流体玻璃」，这一套是「浅色卡片」；两层各用自己的令牌，
 * 由 [UiLayer] 决定当前用哪一层，互不改写对方的值。
 *
 * 设计稿见 `artifacts/sukisu-layer-*.png`，令牌页是 `sukisu-layer-07-tokens.png`。
 */
@Immutable
data class SukiColors(
    /** 页面最底。 */
    val bg: Color,
    /** 卡片底。 */
    val paper: Color,
    /** 内嵌块底（搜索框、次级块）。 */
    val muted: Color,
    /** 主文字。 */
    val ink: Color,
    /** 次文字（值、说明）。 */
    val secondary: Color,
    /** 三级文字（包名、占位）。 */
    val mutedInk: Color,
    /** 卡片内分割线。 */
    val divider: Color,
    /** 强调色（MIUI 橙）。 */
    val accent: Color,
    /** 强调底（导航选中、评分卡）。 */
    val soft: Color,
    /** 压在 [soft] 上的文字。 */
    val accentInk: Color,
    val success: Color,
    val successTint: Color,
    val successPill: Color,
    val danger: Color,
    val dangerTint: Color,
    /** 浮动导航底。 */
    val navBg: Color,
    /** 字标里的 "Ultra"。 */
    val brandBlue: Color,
    /** Ink drawn on translucent navigation glass rather than an opaque tint. */
    val glassInk: Color,
)

/** 浅色档（设计稿口径）。 */
val SukiLightColors = SukiColors(
    bg = Color(0xFFF7F8F6),
    paper = Color(0xFFFFFFFF),
    muted = Color(0xFFF2F5F1),
    ink = Color(0xFF29332E),
    secondary = Color(0xFF4E5A52),
    mutedInk = Color(0xFF8A9690),
    divider = Color(0xFFE9EDE9),
    accent = Color(0xFFFF9402),
    // 强调底往橙里压一档（原来 #FFF3E6 太接近奶黄），压在它上面的字也换成更深的橙棕。
    soft = Color(0xFFFFE9D8),
    accentInk = Color(0xFFA04800),
    success = Color(0xFF3F7F5F),
    successTint = Color(0xFFEAF1EB),
    successPill = Color(0xFFDCEADF),
    danger = Color(0xFFC2453A),
    dangerTint = Color(0xFFFBECEA),
    navBg = Color(0xFFEEF0EC),
    brandBlue = Color(0xFF4166BF),
    glassInk = Color(0xFF1C1F24),
)

/**
 * 深色档。
 *
 * 设计稿只画了浅色，但这一层不能只在浅色下能用 —— 用户开了深色模式就得有对应取值，
 * 否则整屏会变成「白底上的深色文字」直接读不了。这里按浅色档的语义逐个换算，
 * 保持「底更暗、卡片略亮、文字更亮、语义色提亮」的同一套关系。
 */
val SukiDarkColors = SukiColors(
    bg = Color(0xFF0E1110),
    paper = Color(0xFF161A19),
    muted = Color(0xFF1D2221),
    ink = Color(0xFFE8EDEB),
    secondary = Color(0xFFA9B4B0),
    mutedInk = Color(0xFF6E7A76),
    divider = Color(0xFF262C2A),
    accent = Color(0xFFFF9402),
    // 深色档同理：原来的 #FFB45C 在深底上就是一块亮黄，换成偏橙的亮色。
    soft = Color(0xFF2A1B10),
    accentInk = Color(0xFFFF9A45),
    success = Color(0xFF5FAE85),
    successTint = Color(0xFF16241D),
    successPill = Color(0xFF1D3328),
    danger = Color(0xFFE5645A),
    dangerTint = Color(0xFF2A1816),
    navBg = Color(0xFF1B201F),
    brandBlue = Color(0xFF7E9FE0),
    glassInk = Color(0xFFE8EDEB),
)

/**
 * 圆角。取值全部来自设计稿的实测（不是从现有 `XcShapes` 推的）：
 * 状态卡 25、卡片 20、导航 31、搜索框 22、图标砖 12、药丸 10。
 */
@Immutable
data class SukiShapes(
    /** 药丸标签（`LKM`）。 */
    val tag: Dp = 10.dp,
    /** 列表里的图标砖。 */
    val tile: Dp = 12.dp,
    /** 输入框 / 搜索框。 */
    val field: Dp = 22.dp,
    /** 普通卡片（设备、安全、列表项）。 */
    val card: Dp = 20.dp,
    /** 大卡（状态卡、评分卡）。 */
    val cardLg: Dp = 25.dp,
    /** 弹层。 */
    val sheet: Dp = 28.dp,
    /** 浮动导航。 */
    val nav: Dp = 31.dp,
    /** 按钮。 */
    val pill: Dp = 999.dp,
)

/** 间距。 */
object SukiSpace {
    /** 页面左右边距（与第一层页面的 16dp 对齐，切层时版心不跳）。 */
    val page = 16.dp

    /** 卡片之间的竖向间距。 */
    val cardGap = 12.dp

    /** 卡片内左右内边距（与第一层 Xc8Row 的 14dp 对齐）。 */
    val cardPadH = 14.dp

    /** 分组标题到卡片。 */
    val sectionGap = 16.dp

    /** 卡片内单行高度（与第一层 Xc8Row 的 22sp 行高 + 上下各 12dp 对齐）。 */
    val rowHeight = 46.dp
}

/** 字阶（sp）。 */
object SukiType {
    /** 状态卡主标题「内核正常运行」。 */
    val display = 28.sp

    /** 页面标题「超级用户」（与第一层页头 24sp 对齐）。 */
    val title = 24.sp

    /** 副标题。 */
    val subtitle = 16.sp

    /** 列表正文 / 行标题（与第一层行标题 15sp 对齐）。 */
    val body = 15.sp

    /** 包名、标签、药丸。 */
    val caption = 10.sp

    /** 行副标题（与第一层 13sp 对齐）。 */
    val rowSubtitle = 13.sp

    /** 行右侧的值（与第一层 15sp 对齐）。 */
    val rowValue = 15.sp
}
