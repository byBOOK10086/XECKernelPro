package me.weishu.kernelsu.ui.design.sukisu

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.IntSize
import me.weishu.kernelsu.ui.util.GlassInk

/** 只引用根层已解码的位图。滚动、选中项和透镜动画都不改变这些像素。 */
internal val LocalDockWallpaper = staticCompositionLocalOf<DockWallpaper?> { null }

internal data class DockBounds(val root: IntSize, val row: Rect)

/** ContentScale.Crop 居中裁切的逆变换。 */
internal class WallpaperCrop(root: IntSize, private val width: Int, private val height: Int) {
    private val scale = maxOf(root.width.toFloat() / width, root.height.toFloat() / height)
    private val dx = (width * scale - root.width) / 2f
    private val dy = (height * scale - root.height) / 2f

    fun x(px: Float) = ((px + dx) / scale).toInt().coerceIn(0, width - 1)
    fun y(py: Float) = ((py + dy) / scale).toInt().coerceIn(0, height - 1)
}

private class CroppedBitmap(image: ImageBitmap, root: IntSize) {
    private val pixels = image.asAndroidBitmap()
    private val crop = WallpaperCrop(root, image.width, image.height)

    fun color(x: Float, y: Float) = Color(pixels.getPixel(crop.x(x), crop.y(y)))
}

internal data class DockWallpaper(
    val bitmap: ImageBitmap?,
    val solid: Color?,
    val overlay: ImageBitmap?,
    val overlayAlpha: Float,
    val veil: Color,
) {
    /** 每个槽位独立取中心网格，避免左右明暗相反时被整图均值误导。 */
    fun sample(bounds: DockBounds, count: Int): List<Color> {
        val base = bitmap?.let { CroppedBitmap(it, bounds.root) }
        val top = overlay?.let { CroppedBitmap(it, bounds.root) }
        val row = bounds.row
        val slot = row.width / count
        return List(count) { index ->
            var red = 0f
            var green = 0f
            var blue = 0f
            for (i in -2..2) for (j in -2..2) {
                val x = row.left + (index + 0.5f + i * 0.10f) * slot
                val y = row.center.y + j * 0.15f * row.height
                val background = base?.color(x, y) ?: checkNotNull(solid)
                val color = if (top == null) background else {
                    val layer = top.color(x, y)
                    val composite = layer.copy(alpha = layer.alpha * overlayAlpha).compositeOver(background)
                    veil.compositeOver(composite)
                }
                red += color.red
                green += color.green
                blue += color.blue
            }
            Color(red / 25f, green / 25f, blue / 25f)
        }
    }
}

/** 估算玻璃中心的颜色。与 ClearGlassShader 的明暗补偿及 RenderEffect 覆色顺序一致。 */
internal fun dockInk(
    background: Color,
    tint: Color,
    surface: Color,
    shader: Boolean,
    active: Boolean,
): Color {
    val glass = if (shader) {
        val luma = background.red * 0.2126f + background.green * 0.7152f + background.blue * 0.0722f
        val t = ((luma - 0.30f) / 0.48f).coerceIn(0f, 1f)
        val weight = t * t * (3f - 2f * t)
        val shaded = Color.Black.copy(alpha = 0.20f * weight).compositeOver(background)
        val lifted = Color.White.copy(alpha = 0.14f * (1f - weight)).compositeOver(shaded)
        tint.compositeOver(lifted)
    } else {
        tint.compositeOver(surface).copy(alpha = 0.72f).compositeOver(background)
    }
    val luminance = glass.luminance()
    val preferred = Color(GlassInk.inkFor(luminance))
    // 中间灰上近黑可能差一点，保留纯黑兜底。非选中项只在有足够对比度时减淡。
    val ink = if (GlassInk.contrast(preferred.luminance(), luminance) >= GlassInk.MIN_CONTRAST) {
        preferred
    } else Color.Black
    if (!active) {
        val muted = ink.copy(alpha = 0.70f)
        if (GlassInk.contrast(muted.compositeOver(glass).luminance(), luminance) >= GlassInk.MIN_CONTRAST) {
            return muted
        }
    }
    return ink
}
