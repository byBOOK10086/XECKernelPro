package me.weishu.kernelsu.data.home

import android.app.Application
import androidx.compose.ui.graphics.Color
import me.weishu.kernelsu.ui.screen.home.backgroundColor
import me.weishu.kernelsu.ui.screen.home.canvasRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 画布存档的契约测试。
 *
 * 这些用例守的是"用户存档读坏之后不能让首页崩或静默变样"：
 * 未知组件跳过、重复类型收敛成一个、越界数值夹回区间、坏 JSON 返回 null。
 *
 * 用 Robolectric 跑：编解码依赖 `org.json`，纯 JVM 单测拿到的是 Android 桩实现
 * （"Method put in org.json.JSONObject not mocked"），和真机行为不一致。
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class HomeCanvasCodecTest {

    private fun widget(
        type: HomeCanvasWidgetType,
        backgroundArgb: Long? = null,
        borderArgb: Long? = null,
        borderDp: Int = 0,
        cornerDp: Int = 16,
        paddingDp: Int = 16,
    ) = HomeCanvasWidget(
        id = type.key,
        type = type,
        appearance = HomeCanvasAppearance(backgroundArgb, borderArgb, borderDp, cornerDp, paddingDp),
    )

    @Test
    fun `round trip keeps order and appearance`() {
        val draft = HomeCanvasDraft(
            widgets = listOf(
                widget(HomeCanvasWidgetType.SECURITY, cornerDp = 20, borderDp = 1, borderArgb = 0xFF112233),
                widget(HomeCanvasWidgetType.STATUS),
                widget(HomeCanvasWidgetType.MODULES, backgroundArgb = 0x33112233, paddingDp = 12),
            ),
            spacingDp = 16,
            horizontalPaddingDp = 20,
        )

        val decoded = HomeCanvasCodec.decode(HomeCanvasCodec.encode(draft))

        requireNotNull(decoded)
        assertEquals(listOf("security", "status", "modules"), decoded.widgets.map { it.type.key })
        assertEquals(20, decoded.widgets[0].appearance.cornerDp)
        assertEquals(1, decoded.widgets[0].appearance.borderDp)
        assertEquals(0xFF112233L, decoded.widgets[0].appearance.borderArgb)
        assertEquals(0x33112233L, decoded.widgets[2].appearance.backgroundArgb)
        assertEquals(16, decoded.spacingDp)
        assertEquals(20, decoded.horizontalPaddingDp)
    }

    @Test
    fun `version one distinguishes missing transparent and tinted backgrounds`() {
        val raw = """{"version":1,"widgets":[{"type":"status"},{"type":"device","background":0},{"type":"modules","background":538326150}]}"""
        val legacy = requireNotNull(HomeCanvasCodec.decode(raw))
        val restored = requireNotNull(HomeCanvasCodec.decode(HomeCanvasCodec.encode(legacy)))

        assertEquals(1, restored.columns)
        assertEquals(legacy, restored)
        val colors = restored.widgets.map { it.appearance.backgroundColor(Color.White) }
        assertEquals(listOf(Color.White, Color.Transparent, Color(538326150)), colors)
    }

    @Test
    fun `narrow layout leaves two column draft intact for a wider window`() {
        val raw = """{"version":1,"columns":2,"widgets":[{"type":"stats","span":1,"minHeightDp":132},{"type":"security","span":1}]}"""
        val draft = requireNotNull(HomeCanvasCodec.decode(raw))
        val narrow = canvasRows(draft, availableWidthDp = 328f, fontScale = 0.7f)
        assertEquals(listOf("stats", "security"), narrow.map { it.single().id })
        assertTrue(narrow.all { it.single().appearance.span == 2 })
        assertEquals(132, narrow.first().single().appearance.minHeightDp)
        assertTrue(draft.widgets.all { it.appearance.span == 1 })
        assertEquals(draft, HomeCanvasCodec.decode(HomeCanvasCodec.encode(draft)))
        assertEquals(draft.widgets, canvasRows(draft, 600f, 1f).single())
        assertEquals(2, canvasRows(draft, 600f, 1.5f).size)
    }

    @Test
    fun `half width checks spacing and each widgets own padding without reordering`() {
        val draft = HomeCanvasDraft(
            columns = 2,
            spacingDp = 16,
            widgets = listOf(HomeCanvasWidgetType.STATUS, HomeCanvasWidgetType.SUPPORT).map { type ->
                HomeCanvasWidget(type.key, type, HomeCanvasAppearance(span = 1, paddingDp = 16))
            },
        )
        assertEquals(draft.widgets, canvasRows(draft, 384f, 1f).single())
        val padded = draft.widgets.last().copy(appearance = HomeCanvasAppearance(span = 1, paddingDp = 24))
        val mixed = draft.copy(widgets = listOf(draft.widgets.first(), padded))
        val rows = canvasRows(mixed, 384f, 1f)
        assertEquals(listOf("status", "support"), rows.map { it.single().id })
        assertEquals(listOf(1, 2), rows.map { it.single().appearance.span })
        assertEquals(2, canvasRows(draft.copy(spacingDp = 24), 384f, 1f).size)
    }

    @Test
    fun `duplicate types collapse to the first instance`() {
        val normalized = HomeCanvasCodec.normalize(
            HomeCanvasDraft(
                widgets = listOf(
                    widget(HomeCanvasWidgetType.DEVICE, cornerDp = 8),
                    widget(HomeCanvasWidgetType.DEVICE, cornerDp = 24),
                ),
            ),
        )

        assertEquals(1, normalized.widgets.size)
        assertEquals(8, normalized.widgets.single().appearance.cornerDp)
    }

    @Test
    fun `out of range values are clamped`() {
        val normalized = HomeCanvasCodec.normalize(
            HomeCanvasDraft(
                widgets = listOf(
                    widget(
                        HomeCanvasWidgetType.STATS,
                        borderDp = 99,
                        cornerDp = 500,
                        paddingDp = 1,
                    ),
                ),
                spacingDp = 0,
                horizontalPaddingDp = 999,
            ),
        )

        val style = normalized.widgets.single().appearance
        assertEquals(4, style.borderDp)
        assertEquals(36, style.cornerDp)
        assertEquals(8, style.paddingDp)
        assertEquals(4, normalized.spacingDp)
        assertEquals(28, normalized.horizontalPaddingDp)
    }

    @Test
    fun `unknown widget type and unknown schema are dropped`() {
        val known = HomeCanvasCodec.encode(HomeCanvasDraft(widgets = listOf(widget(HomeCanvasWidgetType.SUPPORT))))
        val tampered = known.replace("\"support\"", "\"hologram\"")
        assertTrue(HomeCanvasCodec.decode(tampered)?.widgets?.isEmpty() == true)

        val futureSchema = known.replace("\"version\":1", "\"version\":2")
        assertNull(HomeCanvasCodec.decode(futureSchema))
    }

    @Test
    fun `malformed or oversized payload decodes to null`() {
        assertNull(HomeCanvasCodec.decode(""))
        assertNull(HomeCanvasCodec.decode("{"))
        assertNull(HomeCanvasCodec.decode("x".repeat(9000)))
    }

    @Test
    fun `empty draft round trips as empty`() {
        val decoded = HomeCanvasCodec.decode(HomeCanvasCodec.encode(HomeCanvasDraft()))

        requireNotNull(decoded)
        assertTrue(decoded.widgets.isEmpty())
    }
}
