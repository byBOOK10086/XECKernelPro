package me.weishu.kernelsu.ui.util

import me.weishu.kernelsu.ui.screen.settings.TeeDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TeeDiagnosticsOmkTest {
    private val shaA = "a".repeat(64)
    private val shaB = "b".repeat(64)

    @Test fun bothMissingIsUnknownNotConsistent() {
        assertNull(TeeDiagnostics.omkHashVerdict(carrierPresent = false, carrierSha = null, omkPresent = false, omkSha = null))
    }

    @Test fun oneSidedFileIsInconsistent() {
        assertEquals(
            false,
            TeeDiagnostics.omkHashVerdict(carrierPresent = true, carrierSha = shaA, omkPresent = false, omkSha = null),
        )
        assertEquals(
            false,
            TeeDiagnostics.omkHashVerdict(carrierPresent = false, carrierSha = null, omkPresent = true, omkSha = shaA),
        )
    }

    @Test fun equalHashesAreConsistentAndDifferentHashesAreNot() {
        assertEquals(
            true,
            TeeDiagnostics.omkHashVerdict(carrierPresent = true, carrierSha = shaA, omkPresent = true, omkSha = shaA),
        )
        assertEquals(
            false,
            TeeDiagnostics.omkHashVerdict(carrierPresent = true, carrierSha = shaA, omkPresent = true, omkSha = shaB),
        )
    }

    @Test fun unreadableHashIsUnknownInsteadOfGuessed() {
        assertNull(TeeDiagnostics.omkHashVerdict(carrierPresent = true, carrierSha = null, omkPresent = true, omkSha = shaA))
        assertNull(TeeDiagnostics.omkHashVerdict(carrierPresent = true, carrierSha = shaA, omkPresent = true, omkSha = null))
    }

    @Test fun longHashFixtureIsExpectedShape() {
        // 防止测试夹具与真实 sha256 长度脱节：生产侧只接受 64 位十六进制。
        assertEquals(64, shaA.length)
        assertEquals(64, shaB.length)
    }
}
