package me.weishu.kernelsu.ui.design.token

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * XEC · 形状令牌。
 *
 * 硬性约束：**所有矩形表面都必须取这里的值**。
 *
 * 数值真源是 [XcRadius]（与 [XcShapesDefault] 同源）：
 * `xs=4dp / sm=8dp / md=12dp / lg=16dp / xl=20dp / bar=12dp`，另有 card=17dp、
 * banner=14dp、iconBox=11dp、field=13dp、pill=20dp 等语义档位；
 * [XcShapes.pill] 仍是真正的胶囊半径 999dp。
 * 语义分工：xs 标签/徽标，sm 列表项内嵌块/输入框/缩略图，md 卡片/分组容器，
 * lg 大卡片/面板/底部弹层，xl 对话框/悬浮面板，bar 顶栏/导航栏/悬浮栏。
 */
@Immutable
data class XcShapes(
    /** 4dp：标签、徽标、小药丸。 */
    val xs: Shape,
    /** 8dp：列表项内嵌块、输入框、缩略图。 */
    val sm: Shape,
    /** 12dp：卡片、分组容器（改动这一个值就覆盖全站卡片）。 */
    val md: Shape,
    /** 16dp：大卡片、面板、底部弹层内容。 */
    val lg: Shape,
    /** 20dp：对话框、悬浮面板。 */
    val xl: Shape,
    /** 12dp：顶栏 / 导航栏 / 悬浮栏。 */
    val bar: Shape,
    /** 999dp：开关、分段控件这类真正的胶囊控件。 */
    val pill: Shape,
    /**
     * 2dp：按下高光的圆角半径。
     *
     * 这里单独存一个 `Dp` 而不是复用上面的 [Shape]，是因为按下高光由
     * `drawRoundRect` 直接绘制、需要数值半径，并且还要按控件实际尺寸做一次夹取
     * （见 [me.weishu.kernelsu.ui.design.liquid.XcIndication]）。
     */
    val pressRadius: Dp = 2.dp,
) {
    /** 供聚焦态、按下态使用的内缩一档圆角。 */
    val inner: Shape get() = sm
}

val XcShapesDefault = XcShapes(
    xs = RoundedCornerShape(XcRadius.xs),
    sm = RoundedCornerShape(XcRadius.sm),
    md = RoundedCornerShape(XcRadius.md),
    lg = RoundedCornerShape(XcRadius.lg),
    xl = RoundedCornerShape(XcRadius.xl),
    bar = RoundedCornerShape(XcRadius.bar),
    pill = RoundedCornerShape(999.dp),
)

/**
 * 形状令牌的**数值**形式。
 *
 * 只接受 `Dp` 而不是 `Shape` 的组件必须从这里取值，否则"同一层级用同一半径"
 * 会因为这些组件无法消费 [XcShapes] 而悄悄跑偏：
 * - miuix `Card(cornerRadius = …)`、`CardDefaults.CornerRadius = 16.dp`；
 * - 已移除的 `OverlayDialog` 及其后继 `XDialog` / `XGlassDialog`（圆角统一走 [Xc.shapes]）；
 * - `miuix-squircle` 的 `squircleSurface(cornerRadius = …)` / `squircleBorder(width = …)`。
 *
 * [XcShapesDefault] 也是由这套数值构造出来的，两者不可能不一致。
 * 注意这里是全局常量而非 `CompositionLocal`：半径不随深浅色变化，
 * 做成可主题化只会让"同一个壳在不同页面圆角不同"这类 bug 有可乘之机。
 */
object XcRadius {
    /** 4dp：标签、徽标、小药丸。 */
    val xs = 4.dp
    /** 8dp：列表项内嵌块、输入框、缩略图。 */
    val sm = 8.dp
    /** 12dp：卡片、分组容器（设计稿口径）。 */
    val md = 12.dp
    /** 16dp：大卡片、面板、底部弹层内容。 */
    val lg = 16.dp
    /** 20dp：对话框、悬浮面板。 */
    val xl = 20.dp
    /** 12dp：顶栏 / 导航栏 / 悬浮栏。 */
    val bar = 12.dp
    /** 17dp：参考稿「减量 XEC」的卡面圆角。 */
    val card = 17.dp
    /** 14dp：轻量大卡 / banner / 提示条。 */
    val banner = 14.dp
    /** 11dp：行首图标方块。 */
    val iconBox = 11.dp
    /** 13dp：搜索框 / 输入框。 */
    val field = 13.dp
    /** 20dp：状态药丸 / 小按钮（参考稿口径，与 xl 同值但语义不同）。 */
    val pill = 20.dp
}

val LocalXcShapes = staticCompositionLocalOf { XcShapesDefault }
