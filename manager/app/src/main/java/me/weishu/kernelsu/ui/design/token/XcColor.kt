package me.weishu.kernelsu.ui.design.token

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** MIUI 标志橙，橙色主题的唯一真源（改这一个值就能整体挪色）。 */
private val MIUI_ORANGE = Color(0xFFFF9402)

/**
 * XEC Fluid Glass · 语义色令牌。
 *
 * 这一层刻意不读 miuix / Material3 的配色，而是自带一套完整取值，
 * 目的就是让界面不再"长得像上游库的默认皮肤"。
 * 浅色模式同样自带取值，只统一形状与动效，不另做一套设计。
 */
@Immutable
data class XcColors(
    val isDark: Boolean,
    /** 页面最底：背景图之下的纯色垫底。 */
    val backdrop: Color,
    /** 压在背景图上的渐变遮罩，把照片推向深色流体玻璃的色调。 */
    val backdropScrim: Color,
    /** 玻璃基色。 */
    val surface: Color,
    /** 次级玻璃 / 内嵌块。 */
    val surfaceMuted: Color,
    /** 玻璃上覆色（半透明），叠在模糊之上。 */
    val glassTint: Color,
    /**
     * 透明玻璃（Clear 形态）的本体染色。
     *
     * 浅色档是 [Color.Transparent]——浅色壁纸下保持全透，只靠折射与亮度自适应塑形；
     * 深色档是黑色玻璃：深色壁纸本身已经压暗，透明玻璃再全透就会显得又亮又飘，
     * 这就是"黑液态玻璃"——介质吸光，但折射、菲涅尔亮边与高光全部保留。
     */
    val clearGlassTint: Color = Color.Transparent,
    /** 玻璃 1px 描边，用于在没有模糊的设备上依然能分辨层次。 */
    val glassRim: Color,
    val text: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    /** 强调色的低饱和底，用于选中态、药丸背景。 */
    val accentSoft: Color,
    /** 水滴本体色（已带 alpha）。 */
    val water: Color,
    val danger: Color,
    val warning: Color,
    val success: Color,
) {
    /**
     * 语义色的「容器态」。
     *
     * 告警卡、状态徽章这类容器不能直接用高饱和的语义实色铺满：深色玻璃上
     * 会刺眼，浅色上又会糊成一块。统一按"实色 @ 低透明度压在 [surface] 上"
     * 合成，深浅两档只调 alpha、规则一致，结果本身不透明——容器一旦半透明
     * 就会透出下面的背景图，红/橙直接变成脏色。
     */
    val dangerTint: Color get() = danger.over(surface, if (isDark) 0.22f else 0.13f)

    val warningTint: Color get() = warning.over(surface, if (isDark) 0.22f else 0.15f)

    val successTint: Color get() = success.over(surface, if (isDark) 0.22f else 0.15f)

    /**
     * 压在容器态之上的前景色。
     *
     * 不能直接拿 [danger] / [warning] / [success] 当文字色：这三个实色在浅色档
     * 是给实底用的（`#D93025` / `#D08700`），铺在将近纯白的容器上，14sp 的小字
     * 对比度只有 3:1 上下，读起来发飘；深色档又反过来偏暗。
     *
     * 所以朝 [text] 方向混一档——浅色档 [text] 近黑，混完变深（红更沉、橙更褐）；
     * 深色档 [text] 近白，混完变亮（红转粉、橙转杏）。两档都能拿到 7:1 以上的
     * 对比度，同时保住语义色相。
     */
    val onDangerTint: Color get() = danger.over(text, 0.55f)

    val onWarningTint: Color get() = warning.over(text, 0.55f)

    val onSuccessTint: Color get() = success.over(text, 0.55f)

    /**
     * 语义实色**当实底用**时的前景色（例：告警卡里的实心操作按钮）。
     *
     * [danger] 一族在深浅两档都偏中艳，白色是唯一两档都稳的取值。
     */
    val onSemanticSolid: Color get() = Color.White

    /**
     * 压在 [accent] 实底上的前景色。
     *
     * 以前全站默认白色：浅色 accent #668674 只有 4.02:1，深色 accent
     * #8FAE9B 只有 2.41:1，12–13sp 的文字在深色档基本读不出来。这里按
     * accent 的相对亮度在黑白之间选对比度更高的一侧，用户换 keyColor /
     * Monet / 自定义主题时都自动成立。
     */
    val onAccent: Color
        get() {
            val white = contrastRatio(accent, Color.White)
            val black = contrastRatio(accent, Color.Black)
            return if (white >= black) Color.White else Color.Black
        }

    /** 压在 [danger] 实底上的前景色；深色档的 danger 是浅红，白字会读不清。 */
    val onDangerSolid: Color
        get() {
            val white = contrastRatio(danger, Color.White)
            val black = contrastRatio(danger, Color.Black)
            return if (white >= black) Color.White else Color.Black
        }
}

/** 把 [this] 按 [alpha] 压在 [base] 上，返回一个不透明的合成色。 */
private fun Color.over(base: Color, alpha: Float): Color = Color(
    red = red * alpha + base.red * (1f - alpha),
    green = green * alpha + base.green * (1f - alpha),
    blue = blue * alpha + base.blue * (1f - alpha),
    alpha = 1f,
)

/** WCAG 相对亮度：用于在 accent / 前景之间做黑白选择。 */
private fun Color.relativeLuminance(): Double {
    fun linearize(channel: Float): Double {
        val s = channel.toDouble()
        return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
    }
    return 0.2126 * linearize(red) + 0.7152 * linearize(green) + 0.0722 * linearize(blue)
}

private fun contrastRatio(a: Color, b: Color): Double {
    val l1 = a.relativeLuminance()
    val l2 = b.relativeLuminance()
    val (hi, lo) = if (l1 >= l2) l1 to l2 else l2 to l1
    return (hi + 0.05) / (lo + 0.05)
}

/**
 * 把当前外观的强调色换成运行期派生色（keyColor / Monet / 系统动态色）。
 *
 * 只换强调色本身与由它合成的软底/水色；背景、文字、语义色保持主题原值。
 * 自定义主题（id 非空）不走这条覆盖，主题作者的 accent 优先。
 */
fun XcColors.withAccent(accent: Color): XcColors = copy(
    accent = accent,
    accentSoft = accent.over(surface, if (isDark) 0.22f else 0.14f),
    water = accent.copy(alpha = 0.42f),
)

private val XcDarkBase = XcColors(
    isDark = true,
    backdrop = XcPaletteReduced.dBg,
    backdropScrim = XcPaletteReduced.dBg.copy(alpha = 0.95f),
    surface = XcPaletteReduced.dPaper,
    surfaceMuted = XcPaletteReduced.dPaperMuted,
    glassTint = XcPaletteReduced.dPaper.copy(alpha = 0.55f),
    // 已关闭玻璃形态：这一档保留字段但现在不参与渲染
    clearGlassTint = Color(0x00000000),
    glassRim = XcPaletteReduced.dLine,
    text = XcPaletteReduced.dInk,
    textSecondary = XcPaletteReduced.dInkSecondary,
    textMuted = XcPaletteReduced.dMuted,
    accent = XcPaletteReduced.dGreen,
    accentSoft = XcPaletteReduced.dGreenSoft,
    water = XcPaletteReduced.dGreen.copy(alpha = 0.42f),
    danger = XcPaletteReduced.dDanger,
    warning = XcPaletteReduced.dAmber,
    success = XcPaletteReduced.dSuccess,
)

/**
 * MIUI X 橙色主题（2026-11-18 新增）。
 *
 * 在默认绿色主题的基础上，把 accent 和相关衍生色全部换成 MIUI 标志橙 `#FF9402`。
 * 其余令牌保持不变，只改强调色。
 */
private val XcDarkMiuixOrange = XcDarkBase.copy(
    accent = Color(0xFFFF9402),
    // 深色档的浅橙底：橙色压在深面板上的低饱和结果，不能直接给浅色纸面的 #FFF3E6。
    accentSoft = Color(0xFF3A2A12),
    water = MIUI_ORANGE.copy(alpha = 0.42f),
)

private val XcLightBase = XcColors(
    isDark = false,
    // 「减量 XEC」：奶白纸面 + 纯白卡 + 1px 发丝线，整页不再透出壁纸
    backdrop = XcPaletteReduced.bg,
    backdropScrim = XcPaletteReduced.bg.copy(alpha = 0.95f),
    surface = XcPaletteReduced.paper,
    surfaceMuted = XcPaletteReduced.paperMuted,
    glassTint = XcPaletteReduced.paper.copy(alpha = 0.55f),
    glassRim = XcPaletteReduced.line,
    text = XcPaletteReduced.ink,
    textSecondary = XcPaletteReduced.inkSecondary,
    textMuted = XcPaletteReduced.muted,
    accent = XcPaletteReduced.green,
    accentSoft = XcPaletteReduced.greenSoft,
    water = XcPaletteReduced.green.copy(alpha = 0.42f),
    danger = XcPaletteReduced.danger,
    warning = XcPaletteReduced.amber,
    success = XcPaletteReduced.success,
)

/**
 * MIUI X 橙色浅色主题（2026-11-18 新增）。
 */
private val XcLightMiuixOrange = XcLightBase.copy(
    accent = MIUI_ORANGE,
    // 浅色纸面上的浅橙底。注意必须是 8 位 ARGB：写成 0xFFF3E6 会得到 alpha=0 的全透明。
    accentSoft = Color(0xFFFFF3E6),
    water = MIUI_ORANGE.copy(alpha = 0.42f),
)

/**
 * DARK_AMOLED 档位：底色压到纯黑，面板与分组再抬一档，
 * 否则纯黑底上的面板边界与 1px 分隔线会糊成一片。
 */
private val XcAmoled = XcDarkBase.copy(
    backdrop = Color(0xFF000000),
    backdropScrim = Color(0xF2000000),
    surface = Color(0xFF121613),
    surfaceMuted = Color(0xFF171C18),
    glassTint = Color(0x6B121613),
    glassRim = Color(0xFF272E29),
)

/**
 * DARK_AMOLED 橙色主题。
 */
private val XcAmoledMiuixOrange = XcAmoled.copy(
    accent = MIUI_ORANGE,
    accentSoft = Color(0xFF2A1E0C),
    water = MIUI_ORANGE.copy(alpha = 0.42f),
)

fun xcColorsFor(isDark: Boolean, isAmoled: Boolean = false, useMiuixOrange: Boolean = false): XcColors = when {
    !isDark -> if (useMiuixOrange) XcLightMiuixOrange else XcLightBase
    isAmoled -> if (useMiuixOrange) XcAmoledMiuixOrange else XcAmoled
    else -> if (useMiuixOrange) XcDarkMiuixOrange else XcDarkBase
}

val LocalXcColors = staticCompositionLocalOf { XcDarkBase }
