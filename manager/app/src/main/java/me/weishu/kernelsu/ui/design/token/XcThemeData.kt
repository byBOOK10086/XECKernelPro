package me.weishu.kernelsu.ui.design.token

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * 一套主题解析出来的**全部令牌**。
 *
 * [XcTheme] 拿到它以后直接 provide，于是"换主题 = 换这套值"，全 App 跟着重组一次。
 * 这也是主题系统唯一的注入点：其余 42 个文件、237 处 `Xc.colors.*` 一行都不用改。
 *
 * 约定：
 *  * 没被主题覆盖的令牌一律沿用默认值（[Default] 就是今天的样子）；
 *  * 背景图不进这里 —— 它走 `WallpaperStore` + `wallpaper_light/dark` 那条既有链路，
 *    这里只记住"这套主题想用哪张图"（应用主题时用）；
 *  * [blocks] 里的图**进**这里（而且只放已经落盘的绝对路径）—— 卡片背景图没有
 *    "交给系统壁纸"那一步，它就是主题目录里的一个文件，渲染时按路径直接读。
 */
@Immutable
data class XcThemeData(
    /** 空串 = 默认外观（不是主题）。 */
    val id: String = "",
    val name: String = "",
    val author: String = "",
    val version: String = "",
    val versionCode: Int = 0,
    val dark: XcColors = xcColorsFor(true, useMiuixOrange = true),
    val light: XcColors = xcColorsFor(false, useMiuixOrange = true),
    val amoled: XcColors? = null,
    val shapes: XcShapes = XcShapesDefault,
    val glass: XcGlass = XcGlass.Default,
    val neonDark: XcNeonColors? = null,
    val neonLight: XcNeonColors? = null,
    val backgroundDark: String? = null,
    val backgroundLight: String? = null,
    /**
     * 卡片（区块）背景：区块 id -> 生效背景。
     *
     * 默认空表 = 今天的样子（渲染侧只看"这张卡片有没有自己的背景"）。认不出的区块 id
     * 可以留在这里，没人读就自然没效果 —— 与主题包格式的"未知键忽略"同一条口径。
     */
    val blocks: Map<String, XcBlockBackground> = emptyMap(),
    val fontFamily: androidx.compose.ui.text.font.FontFamily? = null,
    val textOverrides: Map<String, String> = emptyMap(),
) {
    fun colorsFor(isDark: Boolean, isAmoled: Boolean = false): XcColors = when {
        !isDark -> light
        isAmoled -> amoled ?: dark
        else -> dark
    }

    val isDefault: Boolean get() = id.isEmpty()

    companion object {
        val Default = XcThemeData()
    }
}

// ---------------------------------------------------------------- 覆盖映射
//
// 主题里写的是"令牌名 -> #AARRGGBB"。名字 -> 字段的映射只能手写（org.json 零反射的口径，
// 也让未知键天然被忽略）。新增令牌时记得在这里补一行，否则主题改不动它。

/** 颜色令牌名（与主题包/主题仓库文档保持一致）。 */
val XC_COLOR_TOKENS = listOf(
    "backdrop", "backdropScrim", "surface", "surfaceMuted", "glassTint", "clearGlassTint",
    "glassRim", "text", "textSecondary", "textMuted", "accent", "accentSoft", "water",
    "danger", "warning", "success",
)

fun XcColors.withOverrides(overrides: Map<String, Int>): XcColors {
    if (overrides.isEmpty()) return this
    fun pick(name: String, fallback: Color): Color =
        overrides[name]?.let { Color(it) } ?: fallback
    return copy(
        backdrop = pick("backdrop", backdrop),
        backdropScrim = pick("backdropScrim", backdropScrim),
        surface = pick("surface", surface),
        surfaceMuted = pick("surfaceMuted", surfaceMuted),
        glassTint = pick("glassTint", glassTint),
        clearGlassTint = pick("clearGlassTint", clearGlassTint),
        glassRim = pick("glassRim", glassRim),
        text = pick("text", text),
        textSecondary = pick("textSecondary", textSecondary),
        textMuted = pick("textMuted", textMuted),
        accent = pick("accent", accent),
        accentSoft = pick("accentSoft", accentSoft),
        water = pick("water", water),
        danger = pick("danger", danger),
        warning = pick("warning", warning),
        success = pick("success", success),
    )
}

/** 形状令牌名 -> 默认半径（dp）。主题只写想改的档位。 */
val XC_SHAPE_TOKENS = mapOf(
    "xs" to 4, "sm" to 8, "md" to 12, "lg" to 16, "xl" to 20, "bar" to 12, "pressRadius" to 12,
)

fun XcShapes.withOverrides(overrides: Map<String, Int>): XcShapes {
    if (overrides.isEmpty()) return this
    fun dp(name: String, fallback: androidx.compose.ui.unit.Dp): androidx.compose.ui.unit.Dp =
        overrides[name]?.let { it.dp } ?: fallback
    return XcShapes(
        xs = RoundedCornerShape(dp("xs", XcRadius.xs)),
        sm = RoundedCornerShape(dp("sm", XcRadius.sm)),
        md = RoundedCornerShape(dp("md", XcRadius.md)),
        lg = RoundedCornerShape(dp("lg", XcRadius.lg)),
        xl = RoundedCornerShape(dp("xl", XcRadius.xl)),
        bar = RoundedCornerShape(dp("bar", XcRadius.bar)),
        pill = RoundedCornerShape(999.dp),
        pressRadius = dp("pressRadius", pressRadius),
    )
}

/**
 * 编辑器里可调的玻璃参数（1.0 = 默认）。
 *
 * MIUI 8 扁平化后玻璃主动模糊/折射分支不再渲染：`blurRadius`/`refraction`/`specular`/
 * `shadeAlpha`/`sheenAlpha` 已无消费者，继续摆滑块只会让用户以为"调了没反应"。
 * 这里只保留仍有实际渲染效果的 `rimAlpha`（描边浓度）与 `tintAlpha`（透明玻璃颜色
 * 非全透明时的染色浓度）；主题包仍可携带旧键，代码兼容不变。
 */
val XC_GLASS_TOKENS = listOf(
    "tintAlpha", "rimAlpha",
)

fun XcGlass.withOverrides(overrides: Map<String, Float>): XcGlass {
    if (overrides.isEmpty()) return this
    fun pick(name: String, fallback: Float): Float = overrides[name]?.glassFactor() ?: fallback
    return copy(
        blurRadius = pick("blurRadius", blurRadius),
        refraction = pick("refraction", refraction),
        tintAlpha = pick("tintAlpha", tintAlpha),
        rimAlpha = pick("rimAlpha", rimAlpha),
        specular = pick("specular", specular),
        shadeAlpha = pick("shadeAlpha", shadeAlpha),
        sheenAlpha = pick("sheenAlpha", sheenAlpha),
    )
}

/**
 * 模块页霓虹板的覆盖。
 *
 * 这套板子当初**刻意**不进 [XcTheme]（`XcNeon.kt` 顶部注释），所以主题默认不碰它 ——
 * 只有主题包显式写了 `neon.dark/light` 才覆盖，写几个就覆盖几个。这样"模块页与全 App
 * 配色脱节"这件事由主题作者决定，而不是我们替他拍板。
 */
fun XcNeonColors.withOverrides(overrides: Map<String, Int>): XcNeonColors {
    if (overrides.isEmpty()) return this
    fun pick(name: String, fallback: Color): Color = overrides[name]?.let { Color(it) } ?: fallback
    return copy(
        cardBg = pick("cardBg", cardBg),
        cardBorder = pick("cardBorder", cardBorder),
        cardBorderPressed = pick("cardBorderPressed", cardBorderPressed),
        actionBorder = pick("actionBorder", actionBorder),
        actionBgPressed = pick("actionBgPressed", actionBgPressed),
        actionBorderPressed = pick("actionBorderPressed", actionBorderPressed),
        dangerBorderPressed = pick("dangerBorderPressed", dangerBorderPressed),
        dangerBgPressed = pick("dangerBgPressed", dangerBgPressed),
        dangerBorder = pick("dangerBorder", dangerBorder),
        accentPurple = pick("accentPurple", accentPurple),
        accentCyan = pick("accentCyan", accentCyan),
        danger = pick("danger", danger),
        textMain = pick("textMain", textMain),
        textSub = pick("textSub", textSub),
        divider = pick("divider", divider),
        metaBg = pick("metaBg", metaBg),
        metaText = pick("metaText", metaText),
        pillBg = pick("pillBg", pillBg),
        gradientStart = pick("gradientStart", gradientStart),
        gradientEnd = pick("gradientEnd", gradientEnd),
        cardShadow = pick("cardShadow", cardShadow),
        glow = pick("glow", glow),
        fabGlow = pick("fabGlow", fabGlow),
        pageGlowPurple = pick("pageGlowPurple", pageGlowPurple),
        pageGlowCyan = pick("pageGlowCyan", pageGlowCyan),
    )
}

/** 霓虹板的 25 个槽位名，给主题编辑器的"高级"页用。 */
val XC_NEON_TOKENS = listOf(
    "cardBg", "cardBorder", "cardBorderPressed", "actionBorder", "actionBgPressed",
    "actionBorderPressed", "dangerBorderPressed", "dangerBgPressed", "dangerBorder",
    "accentPurple", "accentCyan", "danger", "textMain", "textSub", "divider",
    "metaBg", "metaText", "pillBg", "gradientStart", "gradientEnd",
    "cardShadow", "glow", "fabGlow", "pageGlowPurple", "pageGlowCyan",
)
