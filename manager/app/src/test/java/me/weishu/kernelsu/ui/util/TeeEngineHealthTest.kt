package me.weishu.kernelsu.ui.util

import me.weishu.kernelsu.ui.screen.settings.TeeAttestation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TeeEngineHealthTest {
    private fun proof(
        ok: Boolean = true,
        error: String? = null,
        deviceLocked: Boolean? = true,
        verifiedBootState: Int = TeeAttestation.BootState.VERIFIED,
        googleRoot: Boolean = true,
        chainSize: Int = 3,
    ) = TeeAttestation.Result(
        ok = ok,
        backend = "TEE",
        securityLevel = TeeAttestation.Level.TEE,
        keymasterLevel = TeeAttestation.Level.TEE,
        verifiedBootState = verifiedBootState,
        deviceLocked = deviceLocked,
        osVersion = 35,
        osPatchLevel = 202612,
        chainSize = chainSize,
        chainSubjects = emptyList(),
        googleRoot = googleRoot,
        error = error,
    )

    private fun full(
        engineEnabled: Boolean = true,
        engineDir: String? = "/data/adb/ksu/builtin/tricky_store",
        keymintPid: Int = 123,
        injected: Boolean? = true,
        keyboxOk: Boolean? = true,
        keyboxDaysLeft: Long? = 1381,
        detectorRoute: String? = "on days=1381 root=google",
        omkPresent: Boolean? = true,
        omkConsistent: Boolean? = true,
        attestation: TeeAttestation.Result? = proof(),
    ) = TeeEngineHealth.assessFull(
        engineEnabled = engineEnabled,
        engineDir = engineDir,
        keymintPid = keymintPid,
        injected = injected,
        keyboxOk = keyboxOk,
        keyboxDaysLeft = keyboxDaysLeft,
        detectorRoute = detectorRoute,
        omkPresent = omkPresent,
        omkConsistent = omkConsistent,
        attestation = attestation,
    )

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
        val healthy = full()
        assertTrue(healthy.ok)
        assertTrue(healthy.issues.isEmpty())
        assertTrue(healthy.proofVerified)
    }

    @Test fun fullHealthExplainsEveryFailureInsteadOfReportingGreen() {
        // 注入为真但 keybox 过期：旧实现只看 maps 会报 15/15，现在必须失败。
        val expired = full(keyboxDaysLeft = 0, detectorRoute = "on days=0 root=google")
        assertFalse(expired.ok)
        assertTrue(expired.reasons.contains(TeeEngineHealth.Reason.KEYBOX_EXPIRED))

        // keybox 校验失败 + 路由关闭：检测器拿到真实 TEE，不能伪装 locked。
        val routeOff = full(keyboxOk = false, keyboxDaysLeft = null, detectorRoute = "off keybox-invalid")
        assertFalse(routeOff.ok)
        assertTrue(routeOff.reasons.contains(TeeEngineHealth.Reason.KEYBOX_INVALID))
        assertTrue(routeOff.reasons.contains(TeeEngineHealth.Reason.DETECTOR_ROUTE_OFF))
        assertEquals(
            "off keybox-invalid",
            routeOff.issues.first { it.reason == TeeEngineHealth.Reason.DETECTOR_ROUTE_OFF }.detail,
        )

        // 引擎关闭 + 无树 + 无进程 + 未知注入 + keybox 未知 + 路由缺失 + 证明未取：
        // 每项原因都要出现；OMK 在引擎未启用时不是必需项。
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
        assertEquals(
            listOf(
                TeeEngineHealth.Reason.ENGINE_DISABLED,
                TeeEngineHealth.Reason.ENGINE_TREE_MISSING,
                TeeEngineHealth.Reason.KEYMINT_NOT_RUNNING,
                TeeEngineHealth.Reason.INJECTION_UNKNOWN,
                TeeEngineHealth.Reason.KEYBOX_UNAVAILABLE,
                TeeEngineHealth.Reason.DETECTOR_ROUTE_MISSING,
                TeeEngineHealth.Reason.PROOF_PENDING,
            ),
            none.reasons,
        )
        assertFalse(none.proofVerified)
    }

    @Test fun missingProofNeverReportsHealthy() {
        // R-08: 状态指标全绿但没有现场证明 -> 不能报健康，且要说明是 pending。
        val pending = full(attestation = null)
        assertFalse(pending.ok)
        assertFalse(pending.proofVerified)
        assertEquals(listOf(TeeEngineHealth.Reason.PROOF_PENDING), pending.reasons)

        val failed = full(attestation = proof(ok = false, error = "KeyStore unavailable", deviceLocked = null))
        assertFalse(failed.ok)
        assertEquals(listOf(TeeEngineHealth.Reason.PROOF_FAILED), failed.reasons)
    }

    @Test fun attestationEvaluatorRequiresEveryProofCondition() {
        assertTrue(TeeEngineHealth.assessAttestation(proof()).isEmpty())

        assertTrue(
            TeeEngineHealth.assessAttestation(proof(error = "KeyDescription missing"))
                .any { it.reason == TeeEngineHealth.Reason.PROOF_UNVERIFIED },
        )
        // 证明返回解锁态：检测器仍会看到真实 TEE，不能伪装 locked。
        assertTrue(
            TeeEngineHealth.assessAttestation(proof(deviceLocked = false, verifiedBootState = TeeAttestation.BootState.UNVERIFIED))
                .map { it.reason }
                .containsAll(
                    listOf(
                        TeeEngineHealth.Reason.PROOF_DEVICE_UNLOCKED,
                        TeeEngineHealth.Reason.PROOF_BOOT_UNVERIFIED,
                    ),
                ),
        )
        assertTrue(
            TeeEngineHealth.assessAttestation(proof(googleRoot = false))
                .any { it.reason == TeeEngineHealth.Reason.PROOF_ROOT_UNTRUSTED },
        )
        assertTrue(
            TeeEngineHealth.assessAttestation(proof(chainSize = 1))
                .any { it.reason == TeeEngineHealth.Reason.PROOF_CHAIN_SHORT },
        )
        // 未知锁态（deviceLocked == null）同样不能算证明通过。
        assertTrue(
            TeeEngineHealth.assessAttestation(proof(deviceLocked = null))
                .any { it.reason == TeeEngineHealth.Reason.PROOF_DEVICE_UNLOCKED },
        )
    }

    @Test fun omkSyncIsRequiredOnlyWhenEngineShouldReadIt() {
        // R-04: 引擎开/keymint 在跑时，OMK 缺失、状态未知或不一致都必须失败。
        assertTrue(full(omkPresent = false, omkConsistent = false).reasons.contains(TeeEngineHealth.Reason.OMK_MISSING))
        assertTrue(full(omkPresent = true, omkConsistent = false).reasons.contains(TeeEngineHealth.Reason.OMK_OUT_OF_SYNC))
        assertTrue(full(omkPresent = true, omkConsistent = null).reasons.contains(TeeEngineHealth.Reason.OMK_UNKNOWN))

        // 引擎已关闭且没有 keymint 进程：不要求 OMK 证据（但其他原因仍会列出）。
        val disabled = full(
            engineEnabled = false,
            engineDir = null,
            keymintPid = 0,
            injected = false,
            omkPresent = false,
            omkConsistent = null,
            attestation = proof(),
        )
        assertFalse(disabled.reasons.any { it.name.startsWith("OMK_") })
        // 只关闭开关但 keymint 仍在跑：仍需 OMK 证据，避免“关闭瞬间旧 OMK 还在服务”。
        val windingDown = full(engineEnabled = false, omkPresent = false, omkConsistent = null)
        assertTrue(windingDown.reasons.contains(TeeEngineHealth.Reason.OMK_MISSING))
    }
}
