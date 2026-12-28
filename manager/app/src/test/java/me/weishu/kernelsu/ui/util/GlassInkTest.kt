package me.weishu.kernelsu.ui.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassInkTest {

    @Test fun luminanceEndpointsMatchSrgbDefinition() {
        assertEquals(0f, GlassInk.relativeLuminance(0xFF000000.toInt()), 1e-6f)
        assertEquals(1f, GlassInk.relativeLuminance(0xFFFFFFFF.toInt()), 1e-6f)
    }

    @Test fun luminanceIgnoresAlphaChannel() {
        assertEquals(
            GlassInk.relativeLuminance(0xFF336699.toInt()),
            GlassInk.relativeLuminance(0x00336699),
            1e-6f,
        )
    }

    @Test fun darkImagesNeedNoScrim() {
        assertEquals(0f, GlassInk.scrimAlpha(0f), 1e-6f)
        assertEquals(0f, GlassInk.scrimAlpha(0.1f), 1e-6f)
        assertEquals(0f, GlassInk.scrimAlpha(0.18f), 1e-6f)
    }

    @Test fun scrimAlphaGrowsWithBrightness() {
        val samples = listOf(0.2f, 0.35f, 0.5f, 0.7f, 0.9f, 1f).map { GlassInk.scrimAlpha(it) }
        samples.zipWithNext().forEach { (low, high) ->
            assertTrue("scrim must not decrease: $samples", high >= low)
        }
    }

    @Test fun whiteImageReachesContrastTargetUnderCap() {
        val alpha = GlassInk.scrimAlpha(1f)
        assertTrue("alpha capped", alpha <= GlassInk.MAX_SCRIM)
        val background = 1f * (1f - alpha)
        assertTrue(
            "white ink must clear 4.5:1, got ${GlassInk.whiteContrast(background)}",
            GlassInk.whiteContrast(background) >= 4.5f,
        )
    }

    @Test fun heroScrimKeepsDesignMinimumOnDarkPhotos() {
        val scrim = GlassInk.heroScrim(0.02f)
        assertEquals(0.28f, scrim.top, 1e-6f)
        assertEquals(0.44f, scrim.middle, 1e-6f)
        assertEquals(0.58f, scrim.bottom, 1e-6f)
        assertEquals(0f, scrim.side, 1e-6f)
    }

    @Test fun heroScrimMakesBrightPhotoReadable() {
        val scrim = GlassInk.heroScrim(0.95f)
        val background = 0.95f * (1f - scrim.bottom)
        assertTrue(
            "bright hero must still clear 4.5:1, got ${GlassInk.whiteContrast(background)}",
            GlassInk.whiteContrast(background) >= 4.5f,
        )
        assertTrue("side scrim must stay mild", scrim.side <= 0.45f)
        assertTrue("stops must be ordered", scrim.top < scrim.middle && scrim.middle < scrim.bottom)
    }

    @Test fun heroScrimIsMonotonic() {
        var previous = GlassInk.heroScrim(0f)
        listOf(0.1f, 0.3f, 0.5f, 0.75f, 1f).forEach { luminance ->
            val current = GlassInk.heroScrim(luminance)
            assertTrue(current.bottom >= previous.bottom)
            assertTrue(current.top >= previous.top)
            previous = current
        }
    }

    @Test fun inkForPicksTheReadableSide() {
        assertEquals(GlassInk.WHITE_INK, GlassInk.inkFor(0.02f))
        assertEquals(GlassInk.DARK_INK, GlassInk.inkFor(1f))
        assertEquals(GlassInk.DARK_INK, GlassInk.inkFor(0.6f))
    }
}
