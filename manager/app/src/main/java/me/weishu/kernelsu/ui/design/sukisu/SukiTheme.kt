package me.weishu.kernelsu.ui.design.sukisu

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.border
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import me.weishu.kernelsu.ui.design.token.Xc

/**
 * 第二 UI 层的令牌下发。
 *
 * 只下发这一层自己的令牌；miuix / Material3 / [me.weishu.kernelsu.ui.design.token.XcTheme]
 * 都保持原样 —— 两层是并行的，由 [UiLayer] 决定当前渲染哪一层，不是谁覆盖谁。
 *
 * **两个跟随第一层的地方**（用户要求，不是耦合）：
 *
 * 1. **强调色跟随主题**：这一层不再写死 MIUI 橙，直接读第一层的 [Xc.colors] 强调色，
 *    所以用户在设置里换主题色 / Monet / 系统动态色时，两层一起变。
 * 2. **组件透明度跟随设置**：「组件透明」开关与「背景板透明度」滑杆是第一层的全局偏好，
 *    这一层的卡片/行/导航同样要跟着透 —— 否则第一层全透明、第二层还是实心，看着就是两套。
 *
 * 用 `staticCompositionLocalOf`：读不追踪，切层时整树刷新一次，本来就是想要的行为。
 */
@Composable
fun SukiTheme(
    isDark: Boolean,
    content: @Composable () -> Unit,
) {
    val base = if (isDark) SukiDarkColors else SukiLightColors
    val accent = Xc.colors.accent
    // 压在 soft 上的图标/文字：浅色档往黑里压一档保对比，深色档往白里提一点。
    val accentInk = if (isDark) {
        lerp(accent, Color.White, 0.15f)
    } else {
        lerp(accent, Color.Black, 0.25f)
    }
    val colors = base.copy(
        accent = accent,
        soft = Xc.colors.accentSoft,
        accentInk = accentInk,
    )
    CompositionLocalProvider(
        LocalSukiColors provides colors,
        LocalSukiShapes provides SukiShapes(),
        LocalSukiSurfaceAlpha provides Xc.surfaceAlpha,
        content = content,
    )
}

private val LocalSukiColors = staticCompositionLocalOf { SukiLightColors }
private val LocalSukiShapes = staticCompositionLocalOf { SukiShapes() }

/** 第一层「组件透明 / 背景板透明度」换算出来的面板不透明度（0 = 全透明）。 */
private val LocalSukiSurfaceAlpha = staticCompositionLocalOf { 1f }

/** 令牌读取入口：写法统一成 `Suki.colors.accent` / `Suki.shapes.card`。 */
object Suki {
    val colors: SukiColors
        @Composable @ReadOnlyComposable get() = LocalSukiColors.current

    val shapes: SukiShapes
        @Composable @ReadOnlyComposable get() = LocalSukiShapes.current

    /** 卡片底色。单独开一个属性是为了让调用点不写 `.paper`（语义上它就是卡片底）。 */
    val paper: Color
        @Composable @ReadOnlyComposable get() = colors.paper

    /** 面板不透明度：跟随第一层的「组件透明 / 背景板透明度」。 */
    val surfaceAlpha: Float
        @Composable @ReadOnlyComposable get() = LocalSukiSurfaceAlpha.current
}

/**
 * 把一个底色按当前面板不透明度缩放。
 *
 * 第一层的口径是「滑杆到底（0）时 1px 边线和分隔线一起消失」，所以这里连描边/分隔线
 * 一起缩 —— 不出现"底色没了、框还在"的残影。
 */
@Composable
@ReadOnlyComposable
fun Color.sukiSurface(): Color = copy(alpha = alpha * Suki.surfaceAlpha)

/**
 * 描边 / 分隔线：遮罩档（半透明）不再跟着面板不透明度一起淡掉，改用第一层的亮边
 * [Xc.maskRim]，否则卡片与行之间没有任何边界。
 */
@Composable
@ReadOnlyComposable
fun Color.sukiRim(): Color = if (Suki.surfaceAlpha < 0.999f) Xc.maskRim else sukiSurface()

/**
 * 遮罩档给卡片补一圈亮边；不透明档不加边，保持既有观感。
 *
 * 31483 起透明档不再只是"补边"：调用点已经用 [xPlateIfTranslucent] 画玻璃板，
 * 这里保留原语义给那些只想要边、不想要板面的元素（行、药丸、图标底）。
 */
@Composable
@ReadOnlyComposable
fun Modifier.sukiMaskBorder(shape: Shape): Modifier =
    if (Suki.surfaceAlpha < 0.999f) border(1.dp, Xc.maskRim, shape) else this
