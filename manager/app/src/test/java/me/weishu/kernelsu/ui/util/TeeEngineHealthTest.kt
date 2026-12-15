package me.weishu.kernelsu.ui.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TeeEngineHealthTest {
    @Test fun unavailableObservationNeverRequestsRecovery() {
        assertEquals(TeeEngineHealth.Status.Unknown, TeeEngineHealth.assess(true, 123, null))
        assertEquals(TeeEngineHealth.Status.Unknown, TeeEngineHealth.assess(null, null, null))
        assertEquals(TeeEngineHealth.Status.Unknown, TeeEngineHealth.assess(null, null, true))
    }

    @Test fun allEvidenceIsRequiredForReady() {
        assertEquals(TeeEngineHealth.Status.Ready, TeeEngineHealth.assess(true, 123, true))
        assertEquals(TeeEngineHealth.Status.Broken, TeeEngineHealth.assess(false, 123, true))
        assertEquals(TeeEngineHealth.Status.Broken, TeeEngineHealth.assess(true, 0, true))
        assertEquals(TeeEngineHealth.Status.Broken, TeeEngineHealth.assess(true, 123, false))
    }

    @Test fun malformedProbeIsUnknown() {
        listOf(null, "unknown", "", "2", "true").forEach {
            assertNull(TeeEngineHealth.parseInjection(it))
        }
        assertEquals(true, TeeEngineHealth.parseInjection("1"))
        assertEquals(false, TeeEngineHealth.parseInjection("0"))
    }

    @Test fun fullHealthAcceptsOnlyFullyConsistentEvidence() {
        val healthy = TeeEngineHealth.assessFull(
            engineEnabled = true,
            engineDir = "/data/adb/ksu/builtin/tricky_store",
            keymintPid = 123,
            injected = true,
            keyboxOk = true,
            keyboxDaysLeft = 1381,
            detectorRoute = "on days=1381 root=google",
        )
        assertTrue(healthy.ok)
        assertTrue(healthy.reasons.isEmpty())
    }

    @Test fun fullHealthExplainsEveryFailureInsteadOfReportingGreen() {
        // 注入为真但 keybox 过期：旧实现只看 maps 会报 15/15，现在必须失败。
        val expired = TeeEngineHealth.assessFull(
            engineEnabled = true,
            engineDir = "/data/adb/ksu/builtin/tricky_store",
            keymintPid = 123,
            injected = true,
            keyboxOk = true,
            keyboxDaysLeft = 0,
            detectorRoute = "on days=0 root=google",
        )
        assertFalse(expired.ok)
        assertTrue(expired.reasons.any { it.contains("过期") })

        // keybox 校验失败 + 路由关闭：检测器拿到真实 TEE，不能伪装 locked。
        val routeOff = TeeEngineHealth.assessFull(
            engineEnabled = true,
            engineDir = "/data/adb/ksu/builtin/tricky_store",
            keymintPid = 123,
            injected = true,
            keyboxOk = false,
            keyboxDaysLeft = null,
            detectorRoute = "off keybox-invalid",
        )
        assertFalse(routeOff.ok)
        assertTrue(routeOff.reasons.any { it.contains("keybox") })
        assertTrue(routeOff.reasons.any { it.contains("路由") })

        // 引擎关闭 + 无树 + 无进程 + 未知注入 + 路由缺失：每项原因都要出现。
        val none = TeeEngineHealth.assessFull(
            engineEnabled = false,
            engineDir = null,
            keymintPid = 0,
            injected = null,
            keyboxOk = null,
            keyboxDaysLeft = null,
            detectorRoute = null,
        )
        assertFalse(none.ok)
        assertEquals(6, none.reasons.size)
    }
}
