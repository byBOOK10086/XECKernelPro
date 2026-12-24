package me.weishu.kernelsu.ui.design.glass

import androidx.compose.runtime.Composable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import me.weishu.kernelsu.ui.design.token.Xc

/**
 * 「组件透明 / 背景板透明度」档的**玻璃板**画法。
 *
 * 之前的遮罩档只有两样东西：一层 22% 的平涂底色 + 一圈 1dp 亮边。压在壁纸上就是
 * 一块淡淡的雾，既没有厚度也没有边界，页面看起来「很空」—— 用户反馈的核心问题。
 *
 * 这里给它三层静态的体积线索，全部**不依赖 backdrop**（MIUI 8 换装后模糊/折射整体
 * 关闭，采不到采样源时也必须成立）：
 *
 * 1. **纵向渐变底**：顶亮底暗，暗示板面朝上受光；
 * 2. **顶内侧高光线**：贴着上边缘的一条渐隐亮线，把"这是一块板"说清楚；
 * 3. **外投影**：把板从壁纸上托起来，替代原本不存在的层次。
 *
 * 边界仍由 [Xc.maskRim] 的 1dp 亮边负责；底色浓度由 [Xc.surfaceAlpha] 决定，
 * 两者都还是主题/设置可调。
 */

/** 顶亮底暗的渐变幅度：浅色档提亮、暗色档压暗，都很克制。 */
private const val PlateLiftLight = 0.22f
private const val PlateShadeLight = 0.12f
private const val PlateLiftDark = 0.10f
private const val PlateShadeDark = 0.16f

/** 顶内侧高光线的浓度与长度。 */
private const val PlateHighlightAlphaLight = 0.85f
private const val PlateHighlightAlphaDark = 0.42f

/**
 * 半透明档的容器画法。`fill` 默认 [Xc.surface]（已含组件透明度），`rim` 默认
 * [Xc.maskRim]。
 *
 * 调用点只需把它挂在容器的 `modifier` 上：它自己负责圆角裁剪、底色、投影与描边，
 * **不要**再叠 `.background(Xc.surface)` / `.border(...)`。
 */
@Composable
fun Modifier.xTranslucentPlate(
    shape: Shape,
    fill: Color = Xc.surface,
    rim: Color = Xc.maskRim,
): Modifier {
    val dark = Xc.colors.isDark
    val lift = if (dark) PlateLiftDark else PlateLiftLight
    val shade = if (dark) PlateShadeDark else PlateShadeLight
    val top = fill.compositeTowards(Color.White, lift)
    val bottom = fill.compositeTowards(Color.Black, shade)
    val highlight = Color.White.copy(
        alpha = if (dark) PlateHighlightAlphaDark else PlateHighlightAlphaLight,
    )
    return this
        // 投影必须排在裁剪之前：clip 之后再 shadow 就没有外扩空间了。
        .shadow(
            elevation = 16.dp,
            shape = shape,
            clip = false,
            ambientColor = Color.Black.copy(alpha = 0.18f),
            spotColor = Color.Black.copy(alpha = 0.30f),
        )
        .clip(shape)
        .background(
            brush = Brush.verticalGradient(listOf(top, fill, bottom)),
            shape = shape,
        )
        .drawWithContent {
            drawContent()
            // 顶内侧高光：一条贴着上边、向下渐隐的亮带（1.5dp 高），不占布局尺寸。
            val h = 1.5.dp.toPx()
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(highlight, highlight.copy(alpha = 0f)),
                    startY = 0f,
                    endY = h * 3f,
                ),
                size = androidx.compose.ui.geometry.Size(size.width, h * 3f),
            )
            // 底内侧一条极淡的暗线，和顶部高光一起把板"夹"出来。
            drawRect(
                color = Color.Black.copy(alpha = if (dark) 0.22f else 0.06f),
                topLeft = Offset(0f, size.height - 1f),
                size = androidx.compose.ui.geometry.Size(size.width, 1f),
            )
        }
        // 上亮下暗的渐变描边：比一圈等亮度的线更像"一块有厚度的板"。
        .border(
            width = 1.5.dp,
            brush = Brush.verticalGradient(
                colors = listOf(
                    rim.copy(alpha = (rim.alpha * 1.25f).coerceAtMost(1f)),
                    rim.copy(alpha = (rim.alpha * 0.45f).coerceAtMost(1f)),
                ),
            ),
            shape = shape,
        )
}

/** 把 [other] 按 [amount] 叠到当前颜色上（保持当前 alpha 的"浓度"语义）。 */
private fun Color.compositeTowards(other: Color, amount: Float): Color {
    val a = amount.coerceIn(0f, 1f)
    return Color(
        red = red + (other.red - red) * a,
        green = green + (other.green - green) * a,
        blue = blue + (other.blue - blue) * a,
        alpha = alpha,
    )
}

/**
 * 容器底色的统一入口：**透明档**画玻璃板，**不透明档**原样返回（由调用点继续画
 * 自己原来的实色 + 描边）。
 *
 * 这样每个容器只需要在 modifier 链上挂一次，就不会再出现"有的组件是实板、有的还是
 * 一层平涂"的割裂。嵌套在面板里的行、按钮不要挂它 —— 面板已经提供了体积。
 */
@Composable
fun Modifier.xPlateIfTranslucent(shape: Shape): Modifier =
    if (Xc.surfaceAlpha < 0.999f) this.xTranslucentPlate(shape) else this
