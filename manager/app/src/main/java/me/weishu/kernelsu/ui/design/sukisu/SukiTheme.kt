package me.weishu.kernelsu.ui.design.sukisu

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 第二 UI 层的令牌下发。
 *
 * 只下发这一层自己的令牌；miuix / Material3 / [me.weishu.kernelsu.ui.design.token.XcTheme]
 * 都保持原样 —— 两层是并行的，由 [UiLayer] 决定当前渲染哪一层，不是谁覆盖谁。
 *
 * 用 `staticCompositionLocalOf`：读不追踪，切层时整树刷新一次，本来就是想要的行为。
 */
@Composable
fun SukiTheme(
    isDark: Boolean,
    content: @Composable () -> Unit,
) {
    val colors = if (isDark) SukiDarkColors else SukiLightColors
    CompositionLocalProvider(
        LocalSukiColors provides colors,
        LocalSukiShapes provides SukiShapes(),
        content = content,
    )
}

private val LocalSukiColors = staticCompositionLocalOf { SukiLightColors }
private val LocalSukiShapes = staticCompositionLocalOf { SukiShapes() }

/** 令牌读取入口：写法统一成 `Suki.colors.accent` / `Suki.shapes.card`。 */
object Suki {
    val colors: SukiColors
        @Composable @ReadOnlyComposable get() = LocalSukiColors.current

    val shapes: SukiShapes
        @Composable @ReadOnlyComposable get() = LocalSukiShapes.current

    /** 卡片底色。单独开一个属性是为了让调用点不写 `.paper`（语义上它就是卡片底）。 */
    val paper: Color
        @Composable @ReadOnlyComposable get() = colors.paper
}
