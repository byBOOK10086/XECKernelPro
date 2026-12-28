package me.weishu.kernelsu.ui.screen.home

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import me.weishu.kernelsu.KernelVersion
import me.weishu.kernelsu.ui.design.panel.adjustFraction
import me.weishu.kernelsu.ui.screen.settings.DiagnosticReading
import me.weishu.kernelsu.ui.util.module.LatestVersionInfo
import org.junit.Assert.*
import org.junit.Test

class HomeChecksTest {
    private fun state(status: DaemonProbeStatus, root: Boolean = true, settled: Boolean = true) = HomeUiState(
        kernelVersion = KernelVersion(6, 1, 0), ksuVersion = 31493,
        managerUAPIVersion = 1, kernelUAPIVersion = 1, lkmMode = true, isLkmBundled = true,
        isManager = true, isManagerPrBuild = false, isKernelPrBuild = false,
        requiresNewKernel = false, requiresNewManager = false, isRootAvailable = root,
        isSafeMode = false, isLateLoadMode = false, rootProbeSettled = settled,
        daemonProbeStatus = status, susfsVersion = null, susfsVariant = null,
        checkUpdateEnabled = false, latestVersionInfo = LatestVersionInfo(),
        currentManagerVersionCode = 31493, baseVersionCode = 31493,
        systemInfo = SystemInfo("6.1", "test", "device", "build", "Enforcing", 2),
    )

    @Test fun missingAndUnknownWarningsAreExclusive() {
        val noRoot = state(DaemonProbeStatus.UNKNOWN, root = false)
        assertTrue(noRoot.showRootWarning)
        assertFalse(noRoot.showDaemonMissingWarning || noRoot.showDaemonUnknownWarning)
        val pending = state(DaemonProbeStatus.MISSING, settled = false)
        assertFalse(pending.showRootWarning || pending.showDaemonMissingWarning || pending.showDaemonUnknownWarning)
        val present = state(daemonStatus(true, listOf("XDAEMON=1", "XSELINUX=Enforcing")))
        assertTrue(present.isDaemonPresent)
        assertFalse(present.showDaemonMissingWarning || present.showDaemonUnknownWarning)
        val missing = state(daemonStatus(true, listOf("XDAEMON=0")))
        assertTrue(missing.showDaemonMissingWarning)
        assertFalse(missing.showDaemonUnknownWarning)
        assertEquals(10, XecScore.evaluate(present).total - XecScore.evaluate(missing).total)
    }

    @Test fun incompleteOrAmbiguousOutputNeverRecommendsReinstallation() {
        val inputs = listOf(
            emptyList(), listOf("XSUSFS=1"), listOf("XDAEMON="), listOf("XDAEMON=unknown"),
            listOf("XDAEMON=1", "XDAEMON=0"), listOf("XDAEMON=0", "XDAEMON=0"),
            listOf("XDAEMON=0 "), listOf("XDAEMON= 0"), listOf("XDAEMON=1=0"),
        )
        for (lines in inputs) {
            val state = state(daemonStatus(true, lines))
            assertTrue(lines.toString(), state.showDaemonUnknownWarning)
            assertFalse(state.showDaemonMissingWarning || state.isDaemonPresent)
        }
        assertEquals(DaemonProbeStatus.UNKNOWN, daemonStatus(false, listOf("XDAEMON=0")))
    }

    @Test fun automaticCheckHonorsChangesBeforeAndDuringFetch() = runBlocking {
        val calls = mutableListOf<Boolean>()
        var reads = 0
        var enabled = false
        val client = HomeVersionChecks(
            enabled = { reads++; enabled && reads != 2 },
            fetch = { calls.add(it); LatestVersionInfo(31494) },
            dispatcher = Dispatchers.Unconfined,
        )
        assertNull(client.run(false))
        enabled = true
        reads = 0
        assertNull(client.run(false))
        assertTrue(calls.isEmpty())
        assertEquals(31494, client.run(false)?.versionCode)
        enabled = false
        assertEquals(31494, client.run(true)?.versionCode)
        assertEquals(listOf(false, true), calls)
        enabled = true
        val changing = HomeVersionChecks({ enabled }, { enabled = false; LatestVersionInfo(31494) }, Dispatchers.Unconfined)
        assertNull(changing.run(false))
    }

    @Test fun updateConfirmationAlwaysIncludesExactlyOneDigestOrWarning() {
        val hash = "ab".repeat(32)
        for (notes in listOf("", "notes")) for (sha in listOf("", hash, "bad")) {
            val info = LatestVersionInfo(changelog = notes, sha256 = sha)
            val expected = (if (notes.isBlank()) "" else "notes\n\n") + if (sha == hash) "SHA-256 $hash" else "missing"
            assertEquals(expected, updateConfirmation(info, "missing") { "SHA-256 $it" })
        }
    }

    @Test fun engineHealthDoesNotAssertProof() {
        assertEquals(HomeProof.NOT_RUN, homeProof(false, false, true))
        assertEquals(HomeProof.UNKNOWN, homeProof(true, false, true))
        assertEquals(HomeProof.UNVERIFIED, homeProof(true, true, false))
        assertEquals(HomeProof.VERIFIED, homeProof(true, true, true))
        val engine = state(DaemonProbeStatus.PRESENT).copy(teeHealthy = true)
        assertEquals(HomeProof.UNKNOWN, engine.teeProof)
        assertEquals(XecScore.evaluate(engine).total, XecScore.evaluate(engine.copy(teeProof = HomeProof.VERIFIED)).total)
    }

    @Test fun failedRefreshPreservesOnlyLabelledHistory() {
        val first = DiagnosticReading<String>().invalidate().complete(1, "first").withProof(1, "pass", 123)
        assertEquals("pass", first.summary)
        val pending = first.invalidate()
        assertNull(pending.summary)
        val failed = pending.complete(2, runCatching<String> { error("offline") }.getOrNull())
        assertEquals("first", failed.sample)
        assertTrue(failed.failed)
        assertFalse(failed.current)
        assertNull(failed.proofAtMs)
        assertNull(failed.withProof(1, "late", 234).summary)
        val retry = failed.invalidate().complete(3, "new")
        assertTrue(retry.current)
        assertFalse(retry.failed)
        assertEquals(retry, retry.complete(2, "late"))
        assertNull(retry.withProof(1, "late", 456).summary)
    }

    @Test fun accessibleSliderRejectsInvalidValuesAndClampsBothEnds() {
        val events = mutableListOf<Float>()
        for (target in listOf(-1f, 2f, 0.75f)) assertTrue(adjustFraction(0.5f, target) { events.add(it) })
        for (target in listOf(Float.NaN, Float.POSITIVE_INFINITY, 0.5f)) {
            assertFalse(adjustFraction(0.5f, target) { events.add(it) })
        }
        assertEquals(listOf(0f, 1f, 0.75f), events)
    }
}
