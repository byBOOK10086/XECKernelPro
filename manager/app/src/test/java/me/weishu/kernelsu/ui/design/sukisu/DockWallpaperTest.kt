package me.weishu.kernelsu.ui.design.sukisu

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DockWallpaperTest {
    @Test fun portraitWindowCropsBothSidesOfLandscapeImage() {
        val crop = WallpaperCrop(IntSize(100, 200), 400, 200)
        assertEquals(150, crop.x(0f))
        assertEquals(249, crop.x(99f))
        assertEquals(188, crop.y(188f))
    }

    @Test fun landscapeWindowSamplesOnlyVisibleVerticalStrip() {
        val crop = WallpaperCrop(IntSize(200, 100), 100, 200)
        assertEquals(50, crop.x(100f))
        assertEquals(75, crop.y(0f))
        assertEquals(124, crop.y(99f))
        assertEquals(0, crop.x(-1f))
        assertEquals(99, crop.x(200f))
    }

    @Test fun solidBackgroundSupportsBothTabCountsWithoutBitmap() {
        val bounds = DockBounds(IntSize(400, 900), Rect(30f, 820f, 370f, 870f))
        val source = DockWallpaper(null, Color.White, null, 0f, Color.Black)
        for (count in listOf(2, 4)) assertEquals(List(count) { Color.White }, source.sample(bounds, count))
    }

    @Test fun blackAndWhiteWallpaperOverrideOppositeThemeOnGlass() {
        for (active in listOf(false, true)) {
            val lightTint = Color.White.copy(alpha = if (active) 0.10f else 0.24f)
            val darkTint = if (active) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.26f)
            val lightInk = dockInk(Color.Black, lightTint, Color.White, shader = true, active = active)
            val darkInk = dockInk(Color.White, darkTint, Color.Black, shader = true, active = active)
            assertTrue(lightInk.luminance() > 0.99f)
            assertTrue(darkInk.luminance() < 0.01f)
            if (active) assertEquals(1f, darkInk.alpha, 0f)
        }
    }

    @Test fun renderEffectFallbackAccountsForOpaqueThemeBlend() {
        val dark = dockInk(Color.Black, Color.Transparent, Color.White, shader = false, active = true)
        val light = dockInk(Color.White, Color.Transparent, Color.Black, shader = false, active = true)
        assertTrue(dark.luminance() < 0.01f)
        assertTrue(light.luminance() > 0.99f)
    }

    @Test fun inactiveTextStaysOpaqueWhenDimmingWouldLoseContrast() {
        val ink = dockInk(Color.Gray, Color.Transparent, Color.Gray, shader = false, active = false)
        assertEquals(1f, ink.alpha, 0f)
    }
}
