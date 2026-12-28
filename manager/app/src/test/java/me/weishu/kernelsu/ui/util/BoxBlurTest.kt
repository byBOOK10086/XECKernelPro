package me.weishu.kernelsu.ui.util

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BoxBlurTest {

    @Test fun zeroRadiusIsANoOpCopy() {
        val src = IntArray(9) { 0xFF000000.toInt() or it * 3 }
        val out = BoxBlur.blurArgb(src, 3, 3, radius = 0)
        assertArrayEquals(src, out)
        assertNotSame(src, out)
    }

    @Test fun uniformImageSurvivesEveryPass() {
        val src = IntArray(16) { 0xFF3366AA.toInt() }
        val out = BoxBlur.blurArgb(src, 4, 4, radius = 3, passes = 3)
        out.forEach { assertEquals(0xFF3366AA.toInt(), it) }
    }

    @Test fun impulseSpreadsWithoutEscaping() {
        val width = 9
        val height = 9
        val src = IntArray(width * height) { 0xFF000000.toInt() }
        src[4 * width + 4] = 0xFFFFFFFF.toInt()
        val out = BoxBlur.blurArgb(src, width, height, radius = 1, passes = 1)
        assertEquals(
            "center must dim",
            true,
            (out[4 * width + 4] and 0xFF) < 255,
        )
        assertTrue("neighbour must light up", (out[4 * width + 3] and 0xFF) > 0)
        assertTrue("alpha stays opaque", out.all { (it ushr 24) == 255 })
        assertTrue(
            "mean must stay in range",
            (out.sumOf { it and 0xFF }.toDouble() / out.size) < 255.0,
        )
    }

    @Test fun softenRadiusIsQuantised() {
        assertEquals(0, BoxBlur.softenRadius(0))
        assertEquals(1, BoxBlur.softenRadius(1))
        assertEquals(1, BoxBlur.softenRadius(33))
        assertEquals(2, BoxBlur.softenRadius(34))
        assertEquals(2, BoxBlur.softenRadius(67))
        assertEquals(3, BoxBlur.softenRadius(68))
        assertEquals(3, BoxBlur.softenRadius(100))
    }

    @Test fun budgetAllowsTypicalPortraitWallpaper() {
        assertTrue(384L * 853L <= BoxBlur.PIXEL_BUDGET)
        assertTrue(1024L * 2276L > BoxBlur.PIXEL_BUDGET)
    }
}
