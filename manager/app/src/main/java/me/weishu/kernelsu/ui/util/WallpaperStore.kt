package me.weishu.kernelsu.ui.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/**
 * 自定义背景（本地壁纸）的落盘仓库。
 *
 * 定位：**仅改本地**。这里只往应用私有目录写文件，不申请任何存储权限、不进媒体库、
 * 不联网；卸载应用时随私有目录一起消失。全应用的液态玻璃都采这张图（根层壁纸
 * `Image` 挂着 `layerBackdrop`），所以换图 = 换掉整屏玻璃的折射源。
 *
 * 几个刻意的取舍：
 * - **落盘前重编码**：相册原图动辄 10–30MB（HEIC / PNG / 超采样 JPEG）。直接拷进私有目录
 *   既白占空间，每次冷启动还要多解码一遍。统一降到最长边 [STORE_MAX_EDGE]、JPEG 92 质量，
 *   几百 KB 量级，肉眼无差。
 * - **文件名带时间戳**：同名覆盖会让"按路径 remember 的位图"命中旧内容（路径没变、字节变了）。
 *   这是所有图片类本地缓存都会踩的坑，带时间戳即天然失效。
 * - **解码走 [ImageDecoder]**：它会自动应用 EXIF 方向，`BitmapFactory` 不会——用户竖拍的照片
 *   用后者会横躺 90°。代价是 API 28+，而本模块 minSdk 31，不构成约束。
 */
object WallpaperStore {

    /** 浅色档槽位 id，同时是文件名前缀。 */
    const val LIGHT = "light"

    /** 深色档槽位 id，同时是文件名前缀。 */
    const val DARK = "dark"

    /**
     * 内核状态卡的浅色档槽位。
     *
     * 与 [LIGHT] 分开是 V3 的核心诉求：整页壁纸是柔化的，而状态卡那张图必须**保持清晰**。
     * 两者共用一张图时，"换壁纸"和"换卡面"绑死，也无法给卡面单独挑一张适合压字的图。
     */
    const val HERO_LIGHT = "hero-light"

    /** 内核状态卡的深色档槽位，见 [HERO_LIGHT]。 */
    const val HERO_DARK = "hero-dark"

    /** 壁纸槽位全集（"移除背景图"只清这两个，不碰内核卡图）。 */
    private val WALLPAPER_SLOTS = listOf(LIGHT, DARK)

    /** 该槽位是不是内核卡图槽位。 */
    fun isHeroSlot(slot: String): Boolean = slot == HERO_LIGHT || slot == HERO_DARK

    /**
     * 纯色档的哨兵"文件名"。
     *
     * 用 `@` 前缀是为了和真实文件名（`light-<时间戳>.jpg`）在结构上不可能撞车——这两个档位
     * 不落盘、不解码，只是"这一档固定用某个纯色"的标记。放在同一个设置项里，是为了让
     * "有没有自定义背景""这一档有没有图"这些已有判断一次都不用改。
     */
    const val SOLID_WHITE = "@white"

    /** 纯黑档哨兵，见 [SOLID_WHITE]。 */
    const val SOLID_BLACK = "@black"

    /** 该档位是不是纯色档（纯白 / 纯黑）。 */
    fun isSolid(name: String): Boolean = name == SOLID_WHITE || name == SOLID_BLACK

    /**
     * 纯色档对应的 ARGB 颜色；不是纯色档返回 null。
     *
     * 返回 Int 而不是 Compose 的 `Color`：这个文件是纯工具层（不依赖 Compose），
     * 调用侧用 `Color(argb)` 包一层即可。
     */
    fun solidArgb(name: String): Int? = when (name) {
        SOLID_WHITE -> 0xFFFFFFFF.toInt()
        SOLID_BLACK -> 0xFF000000.toInt()
        else -> null
    }

    /** 落盘最长边：2K 屏横屏放大也够，同时把原图压到几百 KB。 */
    private const val STORE_MAX_EDGE = 2560

    /** 根层壁纸的显示最长边：超过屏幕像素没有意义，只会白占内存。 */
    const val DISPLAY_MAX_EDGE = 2048

    /** 设置页缩略图的最长边：没必要为了一个小方块解码整张图。 */
    const val PREVIEW_MAX_EDGE = 512

    /** 背景模糊 100% 对应的降采样倍率上限（1 + 15 = 16 倍，2048 → 128px）。 */
    private const val BLUR_MAX_SHRINK = 15f

    /** 降采样步长：量化到 64px 一档，拖动条每动 1% 不至于重新解码一次。 */
    private const val BLUR_EDGE_STEP = 64

    private const val DIR_NAME = "wallpapers"
    private const val JPEG_QUALITY = 92

    /** 私有目录下的壁纸目录，按需创建。 */
    fun dir(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { if (!exists()) mkdirs() }

    fun fileOf(context: Context, name: String): File = File(dir(context), name)

    /**
     * 背景模糊百分比 → 根层壁纸的解码最长边。
     *
     * 模糊不用 `Modifier.blur` 实现，而是"解码时就解小、绘制时放大"：根层壁纸同时是全应用
     * 玻璃的采样源，在它上面挂 RenderEffect 会让每一次采样都重跑一遍全屏模糊，滚动时肉眼
     * 可见掉帧；而把 2048px 的图解成 128px 再放大，只在换图/松手时算一次，之后每帧零开销，
     * 观感正是 iOS 那种糊化壁纸。
     *
     * 0% 返回 [DISPLAY_MAX_EDGE]（与原行为完全一致，不多解一次小图）；
     * 其余按 1+15×p 倍降采样并量化到 [BLUR_EDGE_STEP] 一档，下限 128px。
     */
    fun displayEdgeFor(blurPercent: Int): Int {
        val percent = blurPercent.coerceIn(0, 100)
        if (percent == 0) return DISPLAY_MAX_EDGE
        val shrink = 1f + percent / 100f * BLUR_MAX_SHRINK
        val edge = (DISPLAY_MAX_EDGE / shrink / BLUR_EDGE_STEP).roundToInt() * BLUR_EDGE_STEP
        return edge.coerceIn(128, DISPLAY_MAX_EDGE)
    }

    /** 名字为空、纯色档标记、或文件已被清掉都算"没有自定义图"，但前两者各自另有渲染路径。 */
    fun exists(context: Context, name: String): Boolean =
        name.isNotEmpty() && (isSolid(name) || fileOf(context, name).isFile)

    /**
     * 解码一张本地壁纸；文件不存在、格式不支持时返回 null —— 那就是"没有图"，
     * 调用方按无图处理（卡图槽位与背景槽位各自独立回落，互不影响）。
     *
     * [softenRadius] > 0 时在解码结果上再抹一遍盒式模糊（见 [BoxBlur]）：降采样只解决
     * "分辨率过高"，放大时的双线性插值仍会在强边缘留下可见折线，预柔化把那层折线吃掉。
     */
    fun decode(file: File, maxEdge: Int, softenRadius: Int = 0): Bitmap? {
        if (!file.isFile) return null
        return runCatching {
            soften(decodeSource(ImageDecoder.createSource(file), maxEdge), softenRadius)
        }.getOrNull()
    }

    /**
     * 预柔化：一次性把模糊烘进位图。
     *
     * 像素量超过 [BoxBlur.PIXEL_BUDGET] 直接跳过——那种尺寸下双线性放大已经够糊，
     * 硬抹一遍只会在拖动模糊滑杆时把 IO 线程占住，换不来可见收益。
     */
    private fun soften(bitmap: Bitmap, radius: Int): Bitmap {
        if (radius <= 0 || bitmap.isRecycled) return bitmap
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return bitmap
        if (width.toLong() * height.toLong() > BoxBlur.PIXEL_BUDGET) return bitmap
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val blurred = BoxBlur.blurArgb(pixels, width, height, radius)
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        out.setPixels(blurred, 0, width, 0, 0, width, height)
        bitmap.recycle()
        return out
    }

    /**
     * 位图的平均相对亮度，用于"这张图该压多浓的遮罩"。
     *
     * 只采中心 [inset] 之内的一小片网格：`ContentScale.Crop` 会裁掉四周，边缘像素根本不会
     * 出现在卡面上，把它们算进来会把结论往错的方向拉。网格默认 12×12 = 144 次 `getPixel`。
     */
    fun averageLuminance(bitmap: Bitmap, grid: Int = 12, inset: Float = 0.15f): Float {
        if (bitmap.isRecycled) return 0f
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return 0f
        val steps = grid.coerceIn(2, 32)
        val lowX = (width * inset).toInt().coerceIn(0, width - 1)
        val highX = (width * (1f - inset)).toInt().coerceIn(lowX + 1, width)
        val lowY = (height * inset).toInt().coerceIn(0, height - 1)
        val highY = (height * (1f - inset)).toInt().coerceIn(lowY + 1, height)
        var total = 0.0
        var samples = 0
        for (row in 0 until steps) {
            val y = lowY + ((highY - lowY - 1) * row) / (steps - 1)
            for (column in 0 until steps) {
                val x = lowX + ((highX - lowX - 1) * column) / (steps - 1)
                total += GlassInk.relativeLuminance(bitmap.getPixel(x, y))
                samples++
            }
        }
        return if (samples == 0) 0f else (total / samples).toFloat()
    }

    /**
     * 把相册选中的图导入 [slot]，返回新文件名（调用方把它写进设置）。
     *
     * 失败会抛出异常，由调用方提示；成功时同槽位的旧文件会被清掉，不留孤儿文件。
     */
    suspend fun import(context: Context, uri: Uri, slot: String): String = withContext(Dispatchers.IO) {
        val bitmap = decodeSource(ImageDecoder.createSource(context.contentResolver, uri), STORE_MAX_EDGE)
        encodeIntoSlot(context, bitmap, slot)
    }

    /**
     * 同 [import]，但来源是**本地文件**（主题包里的背景图就是这种）。
     *
     * 同样走一遍重编码：主题作者可能塞进一张 20MB 的原图，直接拷进私有目录会白占空间、
     * 每次冷启动还要多解一遍。
     */
    suspend fun importFile(context: Context, source: File, slot: String): String = withContext(Dispatchers.IO) {
        val bitmap = decodeSource(ImageDecoder.createSource(source), STORE_MAX_EDGE)
        encodeIntoSlot(context, bitmap, slot)
    }

    /** 编码落盘 + 清同槽位旧文件；两个 import 入口共用。 */
    private fun encodeIntoSlot(context: Context, bitmap: Bitmap, slot: String): String {
        val target = File(dir(context), "$slot-${System.currentTimeMillis()}.jpg")
        try {
            FileOutputStream(target).use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                    "failed to encode wallpaper"
                }
            }
        } catch (e: Throwable) {
            target.delete()
            throw e
        } finally {
            bitmap.recycle()
        }
        prune(context, slot, keep = target.name)
        return target.name
    }

    /** 删掉某个槽位的全部文件（主题被卸载/恢复默认时清自己留下的那张，不碰别人的）。 */
    fun discardSlot(context: Context, slot: String) {
        dir(context).listFiles()?.forEach { file ->
            if (file.name.startsWith("$slot-")) file.delete()
        }
    }

    /** 丢弃一张壁纸（换图或换成纯色档时调用）。纯色档没有文件，直接忽略。 */
    fun discard(context: Context, name: String) {
        if (name.isEmpty() || isSolid(name)) return
        fileOf(context, name).delete()
    }

    /**
     * 清空两档自定义壁纸（回到"无图"）。
     *
     * 只删壁纸槽位：内核卡图是独立选择，用户点"移除背景图"时不该把它一起丢掉。
     * 旧实现删目录下一切文件 —— V3 加了 hero- 槽位之后那就是静默数据丢失。
     */
    fun clearWallpapers(context: Context) {
        dir(context).listFiles()?.forEach { file ->
            if (WALLPAPER_SLOTS.any { file.name.startsWith("$it-") }) file.delete()
        }
    }

    /**
     * 统一解码入口。
     *
     * `allocator` 必须显式要软件位图：`ImageDecoder` 默认给硬件位图，而硬件位图读不回像素，
     * 后续 `Bitmap.compress()` 会直接失败——这是导入路径上唯一一个"看起来能跑但一定炸"的点。
     *
     * 缩放在解码器内部完成（`setTargetSize`），不是先解全图再缩放：一张 100MP 的原图
     * 若先整解再缩小，峰值内存能到几百 MB。注意 `setTargetSize` 与 `setTargetSampleSize`
     * 互斥，同时调用会抛 `IllegalStateException`，所以这里只用前者。
     */
    private fun decodeSource(source: ImageDecoder.Source, maxEdge: Int): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = maxOf(info.size.width, info.size.height)
            if (maxEdge > 0 && longest > maxEdge) {
                val scale = maxEdge.toFloat() / longest.toFloat()
                decoder.setTargetSize(
                    (info.size.width * scale).roundToInt().coerceAtLeast(1),
                    (info.size.height * scale).roundToInt().coerceAtLeast(1),
                )
            }
        }

    /** 只保留 [keep]，同槽位的其余历史文件一并清理。 */
    private fun prune(context: Context, slot: String, keep: String) {
        dir(context).listFiles()?.forEach { file ->
            if (file.name.startsWith("$slot-") && file.name != keep) file.delete()
        }
    }
}
