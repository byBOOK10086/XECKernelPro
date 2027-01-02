package me.weishu.kernelsu

import org.junit.Assert.assertEquals
import org.junit.Test

class KernelsKmiTest {
    @Test
    fun parsesAllNineSupportedKmiBuilds() {
        val cases = mapOf(
            "5.10.101-android12-9-00001-gabcdef" to "android12-5.10",
            "5.10.101-android13-9-00001-gabcdef" to "android13-5.10",
            "5.15.104-android13-8-00001-gabcdef" to "android13-5.15",
            "5.15.104-android14-8-00001-gabcdef" to "android14-5.15",
            "6.1.75-android14-11-gabcdef" to "android14-6.1",
            "6.6.50-android15-8-g8adecb593e9b-ab12525588" to "android15-6.6",
            "6.12.30-android16-5-gabcdef" to "android16-6.12",
            "6.18.32-android17-5-g0123456789ab-4k" to "android17-6.18-kg5",
            "6.18.65-android17-6-gabcdef012345" to "android17-6.18-kg6",
        )
        cases.forEach { (release, expected) ->
            assertEquals(expected, parseKmiFromRelease(release))
        }
    }

    @Test
    fun generationSplitFallsBackAndClampsLikeKsud() {
        assertEquals("android17-6.18-kg6", formatKmi("android17", "6.18", null))
        assertEquals("android17-6.18-kg6", formatKmi("android17", "6.18", 7))
        assertEquals("android17-6.18-kg5", formatKmi("android17", "6.18", 0))
        assertEquals("android17-6.18-kg5", formatKmi("android17", "6.18", 5))
        assertEquals("android15-6.6", formatKmi("android15", "6.6", 8))
    }

    @Test
    fun nonGkiReleaseDoesNotInventKmi() {
        assertEquals("", parseKmiFromRelease("4.19.152-perf+"))
        assertEquals("", parseKmiFromRelease("6.6.50-custom-vendor"))
    }
}
