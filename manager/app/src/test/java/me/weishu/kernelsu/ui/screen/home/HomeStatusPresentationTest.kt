package me.weishu.kernelsu.ui.screen.home

import me.weishu.kernelsu.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeStatusPresentationTest {
    private fun status(
        version: Int? = null,
        external: Boolean = false,
        root: Boolean = false,
        settled: Boolean = true,
        externalRoot: Boolean = false,
    ) = HomeStatusPresentation(version, external, externalRoot, root, settled)

    @Test fun kernelResponseDoesNotMeanRootAccess() {
        val result = status(version = 1)
        assertTrue(result.running)
        assertFalse(result.active)
        assertFalse(result.canInstall)
        assertEquals(R.string.home_hero_running, result.titleRes)
        assertEquals(R.string.home_hero_idle, result.statusRes)
    }

    @Test fun rootWithoutKernelCanInstall() {
        val result = status(root = true)
        assertFalse(result.running)
        assertTrue(result.active)
        assertTrue(result.canInstall)
        assertEquals(R.string.home_hero_ready_title, result.titleRes)
        assertEquals(R.string.home_hero_ready, result.statusRes)
        assertEquals(R.string.home_hero_ready_subtitle, result.subtitleRes)
    }

    @Test fun externalKernelIsRunningEvenWithoutManagerVersion() {
        val result = status(external = true, root = true)
        assertTrue(result.warningTone)
        assertFalse(result.running)
        assertTrue(result.canInstall)
        assertEquals(R.string.home_hero_external_title, result.titleRes)
        assertEquals(R.string.home_hero_external_root_status, result.statusRes)
        assertEquals(R.string.home_hero_external_subtitle, result.subtitleRes)
        val denied = status(external = true)
        assertEquals(R.string.home_hero_external_root_status, denied.statusRes)
        assertNull(denied.subtitleRes)
    }

    @Test fun externalRootFromAnotherManagerIsWarningAndCanFlashOurs() {
        val result = status(externalRoot = true, root = true)
        assertTrue(result.warningTone)
        assertFalse(result.running)
        assertTrue(result.active)
        assertTrue(result.canInstall)
        assertEquals(R.string.home_hero_external_root_title, result.titleRes)
        assertEquals(R.string.home_hero_external_root_status, result.statusRes)
        assertEquals(R.string.home_hero_external_root_subtitle, result.subtitleRes)
    }

    @Test fun pendingProbeNeverPromisesAccessOrInstallation() {
        for (result in listOf(status(settled = false), status(version = 1, settled = false), status(root = true, settled = false))) {
            assertTrue(result.probing)
            assertFalse(result.active)
            assertFalse(result.canInstall)
            assertEquals(R.string.home_hero_probing, result.statusRes)
            assertNull(result.subtitleRes)
        }
    }

    @Test fun settledStatesDistinguishRunningFromInactive() {
        assertEquals(R.string.home_hero_inactive, status().titleRes)
        assertEquals(R.string.home_hero_idle, status().statusRes)
        val running = status(version = 1, root = true)
        assertFalse(running.canInstall)
        assertEquals(R.string.home_hero_running, running.titleRes)
        assertEquals(R.string.home_hero_ready, running.statusRes)
    }
}
