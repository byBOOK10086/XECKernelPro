package me.weishu.kernelsu.ui.util

/**
 * 可分离盒式模糊。三趟近似高斯，纯整数运算，供**解码阶段一次性**给壁纸做预柔化。
 *
 * 为什么要预柔化而不是在绘制时挂 RenderEffect：根层壁纸同时是全应用玻璃的采样源，
 * 在它上面挂一个实时模糊，等于每一次玻璃采样都重跑一遍全屏卷积，滚动必掉帧。
 * 解小 + 再抹一遍 + 放大绘制，只在换图或松手时算一次，之后每帧零成本。
 *
 * 前提：输入按**直通 alpha**（非预乘）逐通道处理。壁纸一律重编码成 JPEG，alpha 恒为 255，
 * 因此与预乘实现的结果一致；带透明通道的图不要直接走这里。
 */
object BoxBlur {

    /** 模糊半径：按背景模糊百分比分三档，0 表示不动。 */
    fun softenRadius(percent: Int): Int = when {
        percent <= 0 -> 0
        else -> (percent / 34 + 1).coerceIn(1, 3)
    }

    /** 超过这个像素量就不再预柔化，交给放大时的双线性插值——避免拖一下滑杆卡一秒。 */
    const val PIXEL_BUDGET = 700_000L

    fun blurArgb(src: IntArray, width: Int, height: Int, radius: Int, passes: Int = 3): IntArray {
        require(width > 0 && height > 0) { "empty bitmap" }
        require(src.size == width * height) { "pixel count mismatch" }
        if (radius <= 0 || passes <= 0) return src.copyOf()

        val count = width * height
        val channels = Array(4) { channel ->
            IntArray(count) { index -> (src[index] ushr (24 - 8 * channel)) and 0xFF }
        }
        val scratch = IntArray(count)
        for (channel in channels.indices) {
            var current = channels[channel]
            repeat(passes) {
                horizontal(current, scratch, width, height, radius)
                vertical(scratch, current, width, height, radius)
            }
            channels[channel] = current
        }
        return IntArray(count) { index ->
            (channels[0][index] shl 24) or
                (channels[1][index] shl 16) or
                (channels[2][index] shl 8) or
                channels[3][index]
        }
    }

    private fun horizontal(src: IntArray, dst: IntArray, width: Int, height: Int, radius: Int) {
        val window = 2 * radius + 1
        for (y in 0 until height) {
            val row = y * width
            var sum = 0
            for (k in -radius..radius) sum += src[row + k.coerceIn(0, width - 1)]
            for (x in 0 until width) {
                dst[row + x] = sum / window
                sum += src[row + (x + radius + 1).coerceIn(0, width - 1)]
                sum -= src[row + (x - radius).coerceIn(0, width - 1)]
            }
        }
    }

    private fun vertical(src: IntArray, dst: IntArray, width: Int, height: Int, radius: Int) {
        val window = 2 * radius + 1
        for (x in 0 until width) {
            var sum = 0
            for (k in -radius..radius) sum += src[k.coerceIn(0, height - 1) * width + x]
            for (y in 0 until height) {
                dst[y * width + x] = sum / window
                sum += src[(y + radius + 1).coerceIn(0, height - 1) * width + x]
                sum -= src[(y - radius).coerceIn(0, height - 1) * width + x]
            }
        }
    }
}
