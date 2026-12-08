package me.weishu.kernelsu.data.home

import android.app.Application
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
