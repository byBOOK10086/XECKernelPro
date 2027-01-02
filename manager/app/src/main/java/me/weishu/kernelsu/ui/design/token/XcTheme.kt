package me.weishu.kernelsu.ui.design.token

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 「组件透明 / 背景板透明度」拉到底（0）时的**遮罩浓度**：组件不再是"只剩文字"，
 * 而是一层薄纱，壁纸/背景从组件里透出来（参考形式：半透明卡片 + 一圈亮边）。
 */
private const val TransparentMaskAlpha = 0.62f

/**
 * 页面背后**什么都没有**（没设壁纸 / 全局背景）时的遮罩浓度下限。
 *
 * 透明的意义是"透出后面的东西"；后面只有纸色时，把面板降下去只会让整页糊成
 * 一片、边界消失 —— 这正是"看着很空"的来源。所以没有背景可透时把下限抬到 0.86，
 * 基本就是实板，只留一点点透感。
 */
private const val TransparentMaskAlphaNoBackdrop = 0.86f

/** 遮罩档亮边的浓度：浅色档更亮，深色档收一档，避免描边发灰。 */
private const val TransparentMaskRimLight = 0.72f
private const val TransparentMaskRimDark = 0.36f

private fun transparentMaskRim(isDark: Boolean): Color =
    Color.White.copy(alpha = if (isDark) TransparentMaskRimDark else TransparentMaskRimLight)

/**
 * XEC Fluid Glass · 令牌下发。
 *
 * 一次把六组令牌铺到子树里，之后任何组件只通过 [Xc] 取值，
 * 不再直接读 miuix / Material3 的配色，这是"界面不再长得像上游默认皮肤"的关键一步。
 *
 * [theme] 就是**换肤入口**：传 null 用内置默认（= 今天的样子），传一套主题则颜色/形状/
 * 玻璃参数全部来自它。主题只在最外层 provide 一次，全 App 跟着重组一次 —— 这也是
 * `staticCompositionLocalOf` 在这里正合适的原因（读不追踪，换主题本来就要整树刷新）。
 *
 * 注意：这里**只**负责设计令牌，不负责 miuix / Material3 自身的 Theme。
 * 两者是叠加关系——底层仍是 miuix 主题（保住所有既有组件不崩），
 * 上层由 XEC 令牌决定新写的壳层与容器长什么样。
 */
@Composable
fun XcTheme(
    isDark: Boolean,
    isAmoled: Boolean = false,
    theme: XcThemeData? = null,
    /**
     * 运行期强调色覆盖（keyColor / Monet / 系统动态色）。
     *
     * 只对"默认外观"生效：用户装了自定义主题时，主题里的 accent 才是它自己的
     * 设计语言，不能被系统取色悄悄改掉。
     */
    accentOverride: Color? = null,
    /**
     * 组件不透明度的**额外**乘数（默认 1 = 不叠加）。
     *
     * 设置里那个「组件透明」开关走这一条，而不是去改主题包：主题是用户自己导入的资产，
     * 开关是运行期偏好，两者相乘才是"当前该有多透"。0 = 全透明。
     */
    componentAlpha: Float = 1f,
    /**
     * 页面背后是否有壁纸 / 全局背景可透。没有时遮罩档下限抬到
     * [TransparentMaskAlphaNoBackdrop]，避免面板溶进纸色里。
     */
    backdropPresent: Boolean = true,
    content: @Composable () -> Unit,
) {
    val baseColors = remember(isDark, isAmoled, theme) {
        // 自定义主题永远优先；没有主题时才落到内置外观。
        // 内置外观走 MIUI 橙：这是 2026-11-18 定稿的 MIUI X 设计稿口径，
        // 与墨绿那套（useMiuixOrange = false）的差别只有强调色一族。
        theme?.colorsFor(isDark, isAmoled)
            ?: xcColorsFor(isDark, isAmoled, useMiuixOrange = true)
    }
    val themedColors = remember(baseColors, theme, accentOverride) {
        if (accentOverride != null && (theme == null || theme.isDefault)) {
            baseColors.withAccent(accentOverride)
        } else {
            baseColors
        }
    }
    // 填充/线色用的 glassRim 仍按组件透明度缩放（半透明时一起淡）；**边框与分隔线**
    // 改走 [maskRim]：遮罩档（滑杆到底）是一圈亮边，不是"没有边"。
    val colors = remember(themedColors, componentAlpha) {
        val alpha = componentAlpha.coerceIn(0f, 1f)
        if (alpha >= 1f) themedColors else themedColors.copy(glassRim = themedColors.glassRim.scaleAlpha(alpha))
    }
    val maskRim = remember(themedColors, componentAlpha, backdropPresent) {
        when {
            componentAlpha.coerceIn(0f, 1f) >= 1f -> themedColors.glassRim
            // 没有背景可透时不需要"把板从壁纸上托出来"的那圈亮边，用主题自己的线色。
            !backdropPresent -> themedColors.glassRim
            else -> transparentMaskRim(themedColors.isDark)
        }
    }
    // 形状/玻璃/动效是全局的：主题给什么用什么，不给就用默认。
    val shapes = theme?.shapes ?: XcShapesDefault
    val themeGlass = theme?.glass ?: XcGlass.Default
    val glass = remember(themeGlass, componentAlpha, backdropPresent) {
        val alpha = componentAlpha.coerceIn(0f, 1f)
        if (alpha >= 1f) {
            themeGlass
        } else {
            // 滑杆到底不再是"看不见"：0 → 遮罩浓度，100 → 主题自己的不透明度。
            val floor = if (backdropPresent) TransparentMaskAlpha else TransparentMaskAlphaNoBackdrop
            val scale = floor + (1f - floor) * alpha
            themeGlass.copy(surfaceAlpha = (themeGlass.surfaceAlpha * scale).coerceIn(0f, 1f))
        }
    }
    val baseResources = me.weishu.kernelsu.data.theme.ThemeText.originalResources(androidx.compose.ui.platform.LocalResources.current)
    val resources = remember(baseResources, theme?.textOverrides) {
        me.weishu.kernelsu.data.theme.ThemeTextResources(baseResources, theme?.textOverrides.orEmpty())
    }
    CompositionLocalProvider(
        androidx.compose.ui.platform.LocalResources provides resources,
        LocalXcColors provides colors,
        LocalXcMaskRim provides maskRim,
        LocalXcShapes provides shapes,
        LocalXcGlass provides glass,
        // 霓虹板默认 null（= 内置板子）：主题没写 neon 就完全不动模块页。
        LocalXcNeonOverride provides theme?.let { if (isDark) it.neonDark else it.neonLight },
        // 卡片背景默认空表（= 每张卡片都是今天的样子）。这里下发的是**整张表**，
        // 不做明暗筛选：`when`（both/dark/light）是每条背景自己的属性，得由读它的
        // 那一次组合按当时的明暗档判定，而不是在这里预先砍掉一半。
        LocalXcBlocks provides (theme?.blocks ?: emptyMap()),
        LocalXcThemeId provides (theme?.id.orEmpty()),
        LocalXcMotion provides XcMotionDefault,
        // 系统"减少动态效果"只在这一层算一次（内部注册了一个 ContentObserver），
        // 之后所有 `xcDuration()` / `xcSpec()` 读 local —— 避免每个调用点各注册一个观察者。
        LocalXcReducedMotion provides rememberReducedMotion(),
        LocalXcElevations provides XcElevationsDefault,
        // 主题内嵌字体优先；未指定时才使用本机字体预设。
        LocalXcTypography provides XcTypographyDefault.withFont(
            theme?.fontFamily ?: me.weishu.kernelsu.ui.theme.ThemeFonts.current,
        ),
        content = content,
    )
}

/**
 * 卡片（区块）背景的下发点。
 *
 * 与 [LocalXcNeonOverride] 同一套做法（`staticCompositionLocalOf` + 默认值 = 原样）：
 * 默认是空表，所以"没有主题"或"主题没写 blocks"时，任何调用点读到的都是"这张卡片没有
 * 自己的背景"，渲染侧连一次分支都不用多进 —— 既有界面零变化。
 */
val LocalXcBlocks = staticCompositionLocalOf<Map<String, XcBlockBackground>> { emptyMap() }

/**
 * 当前主题 id 的下发点（只有 [Xc.themeId] 一个读者）。
 *
 * 单独开一个 local 而不是让渲染侧去读 `XcBlocks` 的键集合：主题 id 是"缓存该不该失效"
 * 的判据，跟"有哪些区块背景"是两件事，混在一起会让缓存键依赖一堆与它无关的值。
 */
private val LocalXcThemeId = staticCompositionLocalOf { "" }

/**
 * 边框 / 分隔线用的线色。
 *
 * 不透明档 = [XcColors.glassRim]（与今天完全一致）；半透明档不再跟着一起淡掉，
 * 而是一圈亮边 —— 遮罩形式下卡片、行与壁纸之间必须还有边界。
 */
private val LocalXcMaskRim = staticCompositionLocalOf { Color.Transparent }

/**
 * 令牌读取入口。
 *
 * 写法统一成 `Xc.colors.accent` / `Xc.shapes.lg`，
 * 目的是让"这个值是设计令牌"在调用点一眼可辨，而不是混进一堆裸 `16.dp`。
 */
object Xc {
    /** 字号令牌的数值视图；与 [typography] 语义角色保持同源。 */
    val type: XcType get() = XcType

    val colors: XcColors
        @Composable @ReadOnlyComposable get() = LocalXcColors.current

    /** 边框 / 分隔线的线色（遮罩档是一圈亮边，见 [LocalXcMaskRim]）。 */
    val maskRim: Color
        @Composable @ReadOnlyComposable get() = LocalXcMaskRim.current

    val shapes: XcShapes
        @Composable @ReadOnlyComposable get() = LocalXcShapes.current

    /** 玻璃参数的**倍率**（默认全 1.0）。 */
    val glass: XcGlass
        @Composable @ReadOnlyComposable get() = LocalXcGlass.current

    val motion: XcMotion
        @Composable @ReadOnlyComposable get() = LocalXcMotion.current

    val elevations: XcElevations
        @Composable @ReadOnlyComposable get() = LocalXcElevations.current

    val typography: XcTypography
        @Composable @ReadOnlyComposable get() = LocalXcTypography.current

    /**
     * 组件底色（面板 / 行 / 按钮 / 文本域 / 分段控件都用它）。
     *
     * 与 [colors] 里的 `surface` 的差别只有一个：这里乘上了"组件透明度"
     * （[XcGlass.surfaceAlpha]）。全透明时描边与文字不变，分组边界靠 1px 线维持。
     */
    val surface: Color
        @Composable @ReadOnlyComposable get() = colors.surface.copy(alpha = surfaceAlpha)

    /** 次级组件底色（按下态、内嵌块），透明度规则同 [surface]。 */
    val surfaceMuted: Color
        @Composable @ReadOnlyComposable get() = colors.surfaceMuted.copy(alpha = surfaceAlpha)

    /** 当前生效的组件不透明度（0~1），一次算好给上面两个属性与渲染分支共用。 */
    val surfaceAlpha: Float
        @Composable @ReadOnlyComposable get() = glass.surfaceAlpha.coerceIn(0f, 1f)

    /** 全部区块背景（默认空表）。按键取用 [block]。 */
    val blocks: Map<String, XcBlockBackground>
        @Composable @ReadOnlyComposable get() = LocalXcBlocks.current

    /**
     * 当前主题的 id（`空串` = 默认外观）。
     *
     * 给区块背景的解码缓存当键用：同一个区块在"默认外观 / 主题 A / 主题 B"下是不同的图，
     * 缓存只按区块 id 记就会串图。
     */
    val themeId: String
        @Composable @ReadOnlyComposable get() = LocalXcThemeId.current

    /**
     * 取某个区块的背景；没设过就是 null。
     *
     * 这是渲染侧唯一的取值口：卡片只写自己的区块 id，不关心主题表里有没有它。
     * 这里**不**判 `when`（明暗档）—— 判定的唯一实现在 [XcBlockBackground.visibleIn]，
     * 由调用方按当时的明暗档调一次，免得"这里判了一半、那里忘了判"。
     */
    @Composable
    @ReadOnlyComposable
    fun block(id: String): XcBlockBackground? = LocalXcBlocks.current[id]
}
