package me.weishu.kernelsu.ui.screen.tools

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class KeyboxAutoUpdaterTest {
    private fun candidate(
        id: String,
        expiresAt: Long,
        rootType: String = "google",
    ) = KeyboxPoolRepository.Candidate(
        id = id,
        source = "test",
        sourceUrl = "asset://$id",
        fetchedAt = 0L,
        sourceModifiedAt = null,
        validFrom = 0L,
        expiresAt = expiresAt,
        keyCount = 1,
        xml = ByteArray(0),
        rootType = rootType,
    )

    @Test fun rkpIsPreferredEvenWhenAnotherGoogleBoxExpiresLater() {
        val now = 1_000_000_000_000L
        val day = 86_400_000L
        val googleLong = candidate("google-long", now + 1000 * day, "google")
        val rkpShorter = candidate("rkp-short", now + 30 * day, "google_rkp")
        assertEquals("rkp-short", pickAutoCandidate(listOf(googleLong, rkpShorter), now)?.id)
    }

    @Test fun sameRootFallsBackToLongestExpiryAndRejectsNearExpiry() {
        val now = 1_000_000_000_000L
        val day = 86_400_000L
        val soon = candidate("soon", now + 2 * day, "google_rkp")
        val longer = candidate("longer", now + 60 * day, "google_rkp")
        val expired = candidate("expired", now - day, "google_rkp")
        assertEquals("longer", pickAutoCandidate(listOf(soon, longer, expired), now)?.id)
        assertNull(pickAutoCandidate(listOf(soon), now))
        assertNull(pickAutoCandidate(emptyList(), now))
    }
}
