package me.weishu.kernelsu.ui.util

import org.junit.Assert.assertEquals
import org.junit.Test

class TeeEngineSwitchTest {
    @Test
    fun successRequiresZeroExitAndExactStateLine() {
        assertEquals(
            TeeEngineSwitchResult.Success,
            parseTeeEngineSwitchResult(false, 0, "tee=off", "")
        )
        assertEquals(
            TeeEngineSwitchResult.Success,
            parseTeeEngineSwitchResult(true, 0, "tee=on\n", "")
        )
        assertEquals(
            TeeEngineSwitchResult.Failure(TeeSwitchFailureStage.UNKNOWN),
            parseTeeEngineSwitchResult(false, 0, "tee=on", "")
        )
        assertEquals(
            TeeEngineSwitchResult.Failure(TeeSwitchFailureStage.UNKNOWN),
            parseTeeEngineSwitchResult(false, 0, "", "")
        )
    }

    @Test
    fun nonzeroExitParsesKnownStageFromStdoutOrStderr() {
        assertEquals(
            TeeEngineSwitchResult.Failure(TeeSwitchFailureStage.KEYSTORE),
            parseTeeEngineSwitchResult(false, 1, "tee_error=keystore", "")
        )
        assertEquals(
            TeeEngineSwitchResult.Failure(TeeSwitchFailureStage.ROLLBACK),
            parseTeeEngineSwitchResult(false, 1, "", "error: tee_error=rollback\n")
        )
    }

    @Test
    fun unknownOrMalformedStageFallsBackToGenericFailure() {
        assertEquals(
            TeeEngineSwitchResult.Failure(TeeSwitchFailureStage.UNKNOWN),
            parseTeeEngineSwitchResult(false, 1, "tee_error=other", "")
        )
        assertEquals(
            TeeEngineSwitchResult.Failure(TeeSwitchFailureStage.UNKNOWN),
            parseTeeEngineSwitchResult(false, 1, "", "failed")
        )
    }

    @Test
    fun timeoutIsReportedSeparately() {
        assertEquals(
            TeeEngineSwitchResult.Timeout,
            parseTeeEngineSwitchResult(false, -1, "", "", timedOut = true)
        )
    }

    @Test
    fun everyWireStageRoundTrips() {
        TeeSwitchFailureStage.entries.forEach { stage ->
            assertEquals(stage, TeeSwitchFailureStage.parse(stage.wireName))
        }
    }
}
