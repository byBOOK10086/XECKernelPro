package me.weishu.kernelsu.ui.screen.tools

import android.app.Application
import android.content.Context
import java.io.IOException
import kotlinx.coroutines.runBlocking
import me.weishu.kernelsu.data.cloud.KeyboxFeedPolicy
import me.weishu.kernelsu.ui.screen.tools.KeyboxAutoUpdater.Outcome
import me.weishu.kernelsu.ui.util.KeyboxGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class KeyboxAutoUpdaterTest {
    private val day = 86_400_000L
    private val now0 = 1_800_000_000_000L
    private val httpsFeed = listOf("https://feed.invalid/keybox")
    private lateinit var app: Application

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("cloud_keybox_auto", Context.MODE_PRIVATE).edit().clear().commit()
        KeyboxAutoUpdater.resetProcessStateForTest()
    }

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

    private fun allowed() = KeyboxGate.Evaluation(KeyboxGate.Verdict.ALLOWED)

    private fun fetchOf(vararg candidates: KeyboxPoolRepository.Candidate) =
        KeyboxPoolRepository.CloudFetch(candidates.toList(), null)

    @Test fun rkpIsPreferredEvenWhenAnotherGoogleBoxExpiresLater() {
        val now = 1_000_000_000_000L
        val googleLong = candidate("google-long", now + 1000 * day, "google")
        val rkpShorter = candidate("rkp-short", now + 30 * day, "google_rkp")
        assertEquals("rkp-short", pickAutoCandidate(listOf(googleLong, rkpShorter), now)?.id)
    }

    @Test fun sameRootFallsBackToLongestExpiryAndRejectsNearExpiry() {
        val now = 1_000_000_000_000L
        val soon = candidate("soon", now + 2 * day, "google_rkp")
        val longer = candidate("longer", now + 60 * day, "google_rkp")
        val expired = candidate("expired", now - day, "google_rkp")
        assertEquals("longer", pickAutoCandidate(listOf(soon, longer, expired), now)?.id)
        assertNull(pickAutoCandidate(listOf(soon), now))
        assertNull(pickAutoCandidate(emptyList(), now))
    }

    @Test fun feedBlockedThenAllowedFeedRetriesAfterWindow() = runBlocking {
        var clock = now0
        val blocked = KeyboxAutoUpdater.maybeUpdate(
            app,
            now = { clock },
            feedUrls = listOf("http://feed.invalid/keybox"),
            gate = { error("gate must not be probed when the feed policy blocks") },
        )
        assertTrue(blocked is Outcome.FeedBlocked)
        assertEquals(
            KeyboxFeedPolicy.BlockReason.HTTPS_REQUIRED,
            (blocked as Outcome.FeedBlocked).reason,
        )
        // Same process, feed now HTTPS: retry is gated only by the short window.
        KeyboxAutoUpdater.onManualApply(app, "seed-id")
        clock += KeyboxAutoUpdater.FAILURE_RETRY_MS + 1_000L
        var fetched = 0
        val applied = KeyboxAutoUpdater.maybeUpdate(
            app,
            now = { clock },
            feedUrls = httpsFeed,
            gate = { allowed() },
            fetch = {
                fetched++
                fetchOf(candidate("new-id", clock + 60 * day, "google_rkp"))
            },
            apply = { null },
        )
        assertEquals(1, fetched)
        assertTrue(applied is Outcome.Applied)
        assertEquals("new-id", (applied as Outcome.Applied).id)
    }

    @Test fun gateNoRootRetriesImmediatelyWhenRootBecomesReady() = runBlocking {
        var clock = now0
        var gateCalls = 0
        var fetchCalls = 0
        val skipped = KeyboxAutoUpdater.maybeUpdate(
            app,
            now = { clock },
            feedUrls = httpsFeed,
            gate = {
                gateCalls++
                KeyboxGate.Evaluation(KeyboxGate.Verdict.UNKNOWN, noRoot = true)
            },
        )
        assertTrue(skipped is Outcome.Skipped)
        assertEquals(KeyboxGate.Skip.NO_ROOT, (skipped as Outcome.Skipped).skip)

        // No time has passed: the rootReady retry must still run in this process.
        val retried = KeyboxAutoUpdater.maybeUpdate(
            app,
            now = { clock },
            feedUrls = httpsFeed,
            gate = {
                gateCalls++
                allowed()
            },
            fetch = {
                fetchCalls++
                fetchOf()
            },
        )
        assertEquals(2, gateCalls)
        assertEquals(1, fetchCalls)
        assertEquals(Outcome.None, retried)
    }

    @Test fun gateBootLockedRetriesAfterWindow() = runBlocking {
        var clock = now0
        var gateCalls = 0
        val blocked = KeyboxAutoUpdater.maybeUpdate(
            app,
            now = { clock },
            feedUrls = httpsFeed,
            gate = {
                gateCalls++
                KeyboxGate.Evaluation(KeyboxGate.Verdict.BLOCKED_TRUE_LOCKED)
            },
        )
        assertTrue(blocked is Outcome.Skipped)
        assertEquals(KeyboxGate.Skip.BOOT_LOCKED, (blocked as Outcome.Skipped).skip)

        // Inside the short retry window a second call is a no-op (not a process-wide ban).
        val suppressed = KeyboxAutoUpdater.maybeUpdate(
            app,
            now = { clock },
            feedUrls = httpsFeed,
            gate = {
                gateCalls++
                allowed()
            },
            fetch = { fetchOf() },
        )
        assertEquals(Outcome.None, suppressed)
        assertEquals(1, gateCalls)

        clock += KeyboxAutoUpdater.FAILURE_RETRY_MS + 1_000L
        var fetchCalls = 0
        val retried = KeyboxAutoUpdater.maybeUpdate(
            app,
            now = { clock },
            feedUrls = httpsFeed,
            gate = {
                gateCalls++
                allowed()
            },
            fetch = {
                fetchCalls++
                fetchOf()
            },
        )
        assertEquals(2, gateCalls)
        assertEquals(1, fetchCalls)
        assertEquals(Outcome.None, retried)
    }

    @Test fun fetchFailureRespectsRetryWindowAndThenRetries() = runBlocking {
        var clock = now0
        var fetchCalls = 0
        KeyboxAutoUpdater.onManualApply(app, "seed-id")
        val failed = KeyboxAutoUpdater.maybeUpdate(
            app,
            now = { clock },
            feedUrls = httpsFeed,
            gate = { allowed() },
            fetch = {
                fetchCalls++
                throw IOException("offline")
            },
        )
        assertEquals(Outcome.Failed("fetch"), failed)
        assertEquals(1, fetchCalls)

        // Inside the 30-minute window: no second fetch, even though root is ready.
        val suppressed = KeyboxAutoUpdater.maybeUpdate(
            app,
            now = { clock },
            feedUrls = httpsFeed,
            gate = { allowed() },
            fetch = {
                fetchCalls++
                fetchOf(candidate("new-id", clock + 60 * day))
            },
            apply = { null },
        )
        assertEquals(Outcome.None, suppressed)
        assertEquals(1, fetchCalls)

        clock += KeyboxAutoUpdater.FAILURE_RETRY_MS + 1_000L
        val applied = KeyboxAutoUpdater.maybeUpdate(
            app,
            now = { clock },
            feedUrls = httpsFeed,
            gate = { allowed() },
            fetch = {
                fetchCalls++
                fetchOf(candidate("new-id", clock + 60 * day))
            },
            apply = { null },
        )
        assertEquals(2, fetchCalls)
        assertTrue(applied is Outcome.Applied)
    }

    @Test fun successSetsProcessMemoAndForceOverridesIt() = runBlocking {
        var clock = now0
        var gateCalls = 0
        var fetchCalls = 0
        KeyboxAutoUpdater.onManualApply(app, "seed-id")
        val applied = KeyboxAutoUpdater.maybeUpdate(
            app,
            now = { clock },
            feedUrls = httpsFeed,
            gate = {
                gateCalls++
                allowed()
            },
            fetch = {
                fetchCalls++
                fetchOf(candidate("new-id", clock + 60 * day))
            },
            apply = { null },
        )
        assertTrue(applied is Outcome.Applied)
        assertEquals(1, gateCalls)
        assertEquals(1, fetchCalls)

        // Even after the configured interval, a successful check is remembered
        // for the rest of this process.
        clock += 7 * 60 * 60 * 1000L
        val suppressed = KeyboxAutoUpdater.maybeUpdate(
            app,
            now = { clock },
            feedUrls = httpsFeed,
            gate = {
                gateCalls++
                allowed()
            },
            fetch = {
                fetchCalls++
                fetchOf(candidate("newer-id", clock + 60 * day))
            },
            apply = { null },
        )
        assertEquals(Outcome.None, suppressed)
        assertEquals(1, gateCalls)
        assertEquals(1, fetchCalls)

        // force=true is the explicit escape hatch and still goes through gate/feed policy.
        val forced = KeyboxAutoUpdater.maybeUpdate(
            app,
            force = true,
            now = { clock },
            feedUrls = httpsFeed,
            gate = {
                gateCalls++
                allowed()
            },
            fetch = {
                fetchCalls++
                fetchOf(candidate("newer-id", clock + 60 * day))
            },
            apply = { null },
        )
        assertTrue(forced is Outcome.Applied)
        assertEquals(2, gateCalls)
        assertEquals(2, fetchCalls)
    }
}
