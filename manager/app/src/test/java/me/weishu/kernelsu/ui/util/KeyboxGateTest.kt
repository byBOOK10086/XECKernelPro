package me.weishu.kernelsu.ui.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboxGateTest {
    private val bootId = "3f6a1c2e-7b4d-4f0a-9d21-8c5e6a7b8c9d"

    private fun gate(
        unlocked: String = "1",
        bootId: String = this.bootId,
        flash: String = "0",
        verified: String = "orange",
        vbmeta: String = "unlocked",
    ) = buildString {
        append("unlocked=$unlocked\n")
        append("boot_id=$bootId\n")
        append("flash=$flash\n")
        append("verified=$verified\n")
        append("vbmeta=$vbmeta\n")
    }

    @Test fun parsesRealBootGateFileAndToleratesFutureFields() {
        val parsed = KeyboxGate.parseGate(gate() + "captured_at=2026-12-16T00:00:00Z\n")
        assertNotNull(parsed)
        assertTrue(parsed!!.unlocked)
        assertEquals(bootId, parsed.bootId)
        assertEquals("0", parsed.flashLocked)
        assertEquals("orange", parsed.verifiedBoot)
        assertEquals("unlocked", parsed.vbmetaState)
    }

    @Test fun malformedGateFilesFailClosed() {
        assertNull(KeyboxGate.parseGate(""))
        assertNull(KeyboxGate.parseGate("unlocked=1\n"))
        assertNull(KeyboxGate.parseGate("boot_id=$bootId\n"))
        assertNull(KeyboxGate.parseGate("unlocked=yes\nboot_id=$bootId\n"))
        assertNull(KeyboxGate.parseGate("unlocked=1\nboot_id=$bootId\ngarbage-line\n"))
        // CRLF 写入/读取不应导致解析失败。
        assertNotNull(KeyboxGate.parseGate(gate().replace("\n", "\r\n")))
    }

    @Test fun healthyUnlockedDeviceIsAllowedEvenWhenRuntimePropsAreSpoofed() {
        // 正常健康设备：bootstate 会把 ro.boot.* 改写成 locked/green，但 gate 是伪装前
        // 捕获的 unlocked=1；KeyboxGate 不看 ro.boot.*，因此自动/手动签发都能放行。
        val evaluation = KeyboxGate.evaluateGate(KeyboxGate.parseGate(gate()), bootId)
        assertEquals(KeyboxGate.Verdict.ALLOWED, evaluation.verdict)
        assertTrue(evaluation.allowed)
        assertEquals(KeyboxGate.Skip.NONE, evaluation.skip)
        assertEquals("", evaluation.failureCode)
    }

    @Test fun genuinelyLockedOrFakeRelockIsBlocked() {
        // 真锁 / 免解锁 / 伪回锁 / 未形成完整解锁三元组：capture() 写 unlocked=0。
        val locked = KeyboxGate.evaluateGate(KeyboxGate.parseGate(gate(unlocked = "0")), bootId)
        assertEquals(KeyboxGate.Verdict.BLOCKED_TRUE_LOCKED, locked.verdict)
        assertFalse(locked.allowed)
        assertEquals(KeyboxGate.Skip.BOOT_LOCKED, locked.skip)
        assertEquals("gate:locked", locked.failureCode)
    }

    @Test fun staleOrForgedGateIsBlockedAsSpoof() {
        // 上电残留的旧 gate：unlocked=1 但 boot_id 属于上一次启动。
        val staleUnlocked = KeyboxGate.evaluateGate(
            KeyboxGate.parseGate(gate(bootId = "00000000-0000-0000-0000-000000000000")),
            bootId,
        )
        assertEquals(KeyboxGate.Verdict.BLOCKED_SPOOF, staleUnlocked.verdict)
        assertEquals(KeyboxGate.Skip.BOOT_SPOOF, staleUnlocked.skip)
        assertEquals("gate:spoof", staleUnlocked.failureCode)

        // 旧 gate 写 unlocked=0 同样不能当成本次启动的“真锁”结论，仍按陈旧/伪造拦下。
        val staleLocked = KeyboxGate.evaluateGate(
            KeyboxGate.parseGate(gate(unlocked = "0", bootId = "stale")),
            bootId,
        )
        assertEquals(KeyboxGate.Verdict.BLOCKED_SPOOF, staleLocked.verdict)
        assertEquals(KeyboxGate.Skip.BOOT_SPOOF, staleLocked.skip)
    }

    @Test fun unlockedVerdictWithContradictoryRawTripleIsSpoof() {
        // 文件声称 unlocked=1，但原始三元组是 locked/green：与 capture() 的写法矛盾，
        // 不能信“unlocked=1”，失败关闭并按伪造/损坏处理。
        val forged = KeyboxGate.evaluateGate(
            KeyboxGate.parseGate(gate(flash = "1", verified = "green", vbmeta = "locked")),
            bootId,
        )
        assertEquals(KeyboxGate.Verdict.BLOCKED_SPOOF, forged.verdict)
        assertEquals("raw boot triple incoherent", forged.detail)

        // 不完整三元组（截断/旧格式）也无法证明 unlocked=1 合法 -> UNKNOWN。
        val truncated = KeyboxGate.evaluateGate(
            KeyboxGate.parseGate("unlocked=1\nboot_id=$bootId\n"),
            bootId,
        )
        assertEquals(KeyboxGate.Verdict.UNKNOWN, truncated.verdict)
        assertEquals(KeyboxGate.Skip.GATE_UNKNOWN, truncated.skip)
    }

    @Test fun missingVbmetaDeviceStateIsToleratedButExplicitLockedStillVetoes() {
        // 小米 Android 17（2026-12-18 bugreport）不发布 ro.boot.vbmeta.device_state：
        // capture 写出 vbmeta= 空值 + unlocked=1，这里必须按 ALLOWED 放行。
        val tolerated = KeyboxGate.evaluateGate(KeyboxGate.parseGate(gate(vbmeta = "")), bootId)
        assertEquals(KeyboxGate.Verdict.ALLOWED, tolerated.verdict)
        assertTrue(tolerated.allowed)

        // 显式 vbmeta=locked 仍然矛盾 -> BLOCKED_SPOOF。
        val vetoed = KeyboxGate.evaluateGate(KeyboxGate.parseGate(gate(vbmeta = "locked")), bootId)
        assertEquals(KeyboxGate.Verdict.BLOCKED_SPOOF, vetoed.verdict)
        assertEquals("raw boot triple incoherent", vetoed.detail)
    }

    @Test fun missingGateOrUnreadableBootIdIsUnknownAndFailsClosed() {
        val missing = KeyboxGate.evaluateGate(null, bootId)
        assertEquals(KeyboxGate.Verdict.UNKNOWN, missing.verdict)
        assertEquals(KeyboxGate.Skip.GATE_UNKNOWN, missing.skip)
        assertEquals("gate:unknown", missing.failureCode)

        val noBootId = KeyboxGate.evaluateGate(KeyboxGate.parseGate(gate()), "  ")
        assertEquals(KeyboxGate.Verdict.UNKNOWN, noBootId.verdict)
        assertFalse(noBootId.allowed)
    }

    @Test fun noRootIsReportedSeparatelyAndNeverAllowed() {
        val noRoot = KeyboxGate.Evaluation(KeyboxGate.Verdict.UNKNOWN, noRoot = true, detail = "no root")
        assertFalse(noRoot.allowed)
        assertEquals(KeyboxGate.Skip.NO_ROOT, noRoot.skip)
        assertEquals("gate:no-root", noRoot.failureCode)
    }

    @Test fun failureCodesMapBackToSkipReasons() {
        assertEquals(KeyboxGate.Skip.NO_ROOT, KeyboxGate.skipForFailureCode("gate:no-root"))
        assertEquals(KeyboxGate.Skip.BOOT_LOCKED, KeyboxGate.skipForFailureCode("gate:locked"))
        assertEquals(KeyboxGate.Skip.BOOT_SPOOF, KeyboxGate.skipForFailureCode("gate:spoof"))
        assertEquals(KeyboxGate.Skip.GATE_UNKNOWN, KeyboxGate.skipForFailureCode("gate:unknown"))
        assertEquals(KeyboxGate.Skip.GATE_UNKNOWN, KeyboxGate.skipForFailureCode("gate:error"))
        assertNull(KeyboxGate.skipForFailureCode("carrier:set-custom"))
        assertNull(KeyboxGate.skipForFailureCode(null))
    }

    @Test fun manualPathDoesNotOverrideBootLock() {
        // R-06/R-07: 手动签发与自动路径同口径——真锁/陈旧/未知都不允许；
        // 这里用纯评估结果锁定策略，避免以后又引入 checkManual 绕过。
        val locked = KeyboxGate.evaluateGate(KeyboxGate.parseGate(gate(unlocked = "0")), bootId)
        assertEquals(KeyboxGate.Skip.BOOT_LOCKED, locked.skip)
        assertFalse(locked.allowed)
        val allowed = KeyboxGate.evaluateGate(KeyboxGate.parseGate(gate()), bootId)
        assertTrue(allowed.allowed)
    }
}
