package me.weishu.kernelsu.ui.util

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * 玻璃/图片前景的可读性算术。
 *
 * 存在的理由：V3 的内核状态卡是一张**用户自选**的图片，任何一张图都可能比设计稿亮得多。
 * 旧实现把压暗渐变写死成 0.28/0.44/0.58，白字压在一张雪景上实测对比度只有 1.3–2.2，
 * 也就是"字看不清"不是审美问题而是算术问题。这里把"要多浓的遮罩才够读"算出来，
 * 让调用方拿它跟设计下限取大值，而不是靠调参。
 *
 * 全部是纯 JVM 算术（不碰 `android.graphics`），单测直接跑。
 */
object GlassInk {

    /** 正文对比度门槛：WCAG AA 对普通文字的要求。 */
    const val MIN_CONTRAST = 4.5f

    /** 压在照片上的前景色：白字。 */
    const val WHITE_INK = 0xFFFFFFFF.toInt()

    /** 浅色图上的前景色：与主题 `text` 同族的近黑，不用纯黑（纯黑在照片上发脏）。 */
    const val DARK_INK = 0xFF10151C.toInt()

    /** 遮罩浓度上限：再高图就只剩一块黑，宁可让调用方换一张图。 */
    const val MAX_SCRIM = 0.82f

    /** sRGB 单通道 → 线性光。 */
    fun linearize(channel: Int): Float {
        val c = channel.coerceIn(0, 255) / 255f
        return if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    }

    /** 0xAARRGGBB → 相对亮度（WCAG 定义，忽略 alpha）。 */
    fun relativeLuminance(argb: Int): Float {
        val r = linearize((argb ushr 16) and 0xFF)
        val g = linearize((argb ushr 8) and 0xFF)
        val b = linearize(argb and 0xFF)
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    /** 两档亮度之间的对比度，参数顺序无关。 */
    fun contrast(luminanceA: Float, luminanceB: Float): Float {
        val hi = max(luminanceA, luminanceB)
        val lo = min(luminanceA, luminanceB)
        return (hi + 0.05f) / (lo + 0.05f)
    }

    /** 白字压在该亮度上还剩多少对比度。 */
    fun whiteContrast(background: Float): Float = contrast(1f, background)

    /**
     * 让白字达到 [target] 对比度所需的最小黑色遮罩 alpha。
     *
     * 黑色遮罩把背景亮度压成 `L × (1 − a)`，代入对比度定义解出：
     * `a ≥ 1 − (1.05 / target − 0.05) / L`。已经很暗的图返回 0——不该再压。
     */
    fun scrimAlpha(
        luminance: Float,
        target: Float = MIN_CONTRAST,
        cap: Float = MAX_SCRIM,
    ): Float {
        val l = luminance.coerceIn(0f, 1f)
        if (l <= 0f) return 0f
        val maxBackground = 1.05f / target - 0.05f
        if (l <= maxBackground) return 0f
        return (1f - maxBackground / l).coerceIn(0f, cap)
    }

    /** 给定背景亮度，返回对比度更高的那支前景色。 */
    fun inkFor(background: Float): Int {
        val white = whiteContrast(background)
        val dark = contrast(relativeLuminance(DARK_INK), background)
        return if (white >= dark) WHITE_INK else DARK_INK
    }

    /**
     * 内核状态卡的压暗参数。
     *
     * [top] / [middle] / [bottom] 是竖向渐变的三个 stop，[side] 是左侧横向渐变的起点——
     * 标题与三格数字都在左半屏，右边留亮才不会把照片压成一块灰。
     * 三个竖向 stop 都跟计算值挂钩，保证最亮的那张图在文字区也能过 4.5。
     */
    data class HeroScrim(
        val top: Float,
        val middle: Float,
        val bottom: Float,
        val side: Float,
    )

    fun heroScrim(luminance: Float): HeroScrim {
        val need = scrimAlpha(luminance)
        val bottom = max(0.58f, need)
        return HeroScrim(
            top = max(0.28f, bottom * 0.48f),
            middle = max(0.44f, bottom * 0.72f),
            bottom = bottom,
            side = if (need <= 0f) 0f else (bottom * 0.55f).coerceAtMost(0.45f),
        )
    }
}
