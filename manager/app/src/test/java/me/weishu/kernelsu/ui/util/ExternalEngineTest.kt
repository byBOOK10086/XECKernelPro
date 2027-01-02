package me.weishu.kernelsu.ui.util

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ExternalEngineTest {

    private fun ok(out: String) = CommandCaptureResult(code = 0, out = out, err = "")

    @Test
    fun statusParsesMarkerAndMovedBackupRecords() {
        val result = parseExternalEngineStatus(
            ok(
                """
                {
                  "suppressed": [
                    {
                      "id": "tricky_store",
                      "kind": "marker",
                      "module_dir": "/data/adb/modules/tricky_store",
                      "disable_path": "/data/adb/modules/tricky_store/disable",
                      "marker_path": "/data/adb/modules/tricky_store/.xudc_suppressed_by_builtin",
                      "backup_path": null,
                      "restorable": true
                    },
                    {
                      "id": "oh_my_keymint",
                      "kind": "moved_backup",
                      "module_dir": "/data/adb/modules/oh_my_keymint",
                      "disable_path": null,
                      "marker_path": null,
                      "backup_path": "/data/adb/xudc/backup/oh_my_keymint-1",
                      "restorable": false
                    }
                  ]
                }
                """.trimIndent(),
            ),
        ) as ExternalEngineStatusResult.Available
        assertEquals(2, result.suppressed.size)
        val marker = result.suppressed[0]
        assertEquals("tricky_store", marker.id)
        assertEquals(ExternalEngineKind.MARKER, marker.kind)
        assertEquals("/data/adb/modules/tricky_store", marker.moduleDir)
        assertEquals("/data/adb/modules/tricky_store/disable", marker.disablePath)
        assertEquals(
            "/data/adb/modules/tricky_store/.xudc_suppressed_by_builtin",
            marker.markerPath,
        )
        assertEquals(null, marker.backupPath)
        assertTrue(marker.restorable)
        val moved = result.suppressed[1]
        assertEquals("oh_my_keymint", moved.id)
        assertEquals(ExternalEngineKind.MOVED_BACKUP, moved.kind)
        assertEquals("/data/adb/xudc/backup/oh_my_keymint-1", moved.backupPath)
        assertEquals(null, moved.disablePath)
        assertFalse(moved.restorable)
    }

    @Test
    fun emptyStatusListIsAvailableAndNotEmptyFailure() {
        val result = parseExternalEngineStatus(ok("""{"suppressed":[]}"""))
        assertTrue(result is ExternalEngineStatusResult.Available)
        assertTrue((result as ExternalEngineStatusResult.Available).suppressed.isEmpty())
    }

    @Test
    fun statusRejectsMalformedAndIncompletePayloads() {
        val payloads = listOf(
            "not json",
            "{}",
            """{"suppressed":{}}""",
            """{"suppressed":[{"id":"tricky_store"}]}""",
            """{"suppressed":[{"id":"tricky_store","kind":"unknown","module_dir":"/m","disable_path":null,"marker_path":null,"backup_path":null,"restorable":true}]}""",
            """{"suppressed":[{"id":"tricky_store","kind":"marker","module_dir":"/m","disable_path":null,"marker_path":null,"backup_path":null,"restorable":"true"}]}""",
            """{"suppressed":[{"id":" ","kind":"marker","module_dir":"/m","disable_path":null,"marker_path":null,"backup_path":null,"restorable":true}]}""",
        )
        payloads.forEach { payload ->
            val result = parseExternalEngineStatus(ok(payload))
            assertTrue("payload should fail: $payload", result is ExternalEngineStatusResult.Failed)
            assertEquals(
                ExternalEngineErrorKind.MALFORMED_RESPONSE,
                (result as ExternalEngineStatusResult.Failed).error.kind,
            )
        }
    }

    @Test
    fun statusTimeoutAndNonzeroExitFailClosed() {
        val timeout = parseExternalEngineStatus(
            CommandCaptureResult(code = -1, out = """{"suppressed":[]}""", err = "timeout", timedOut = true),
        ) as ExternalEngineStatusResult.Failed
        assertEquals(ExternalEngineErrorKind.TIMEOUT, timeout.error.kind)

        val denied = parseExternalEngineStatus(
            CommandCaptureResult(code = 1, out = """{"suppressed":[]}""", err = "permission denied"),
        ) as ExternalEngineStatusResult.Failed
        assertEquals(ExternalEngineErrorKind.COMMAND_FAILED, denied.error.kind)
        assertTrue(denied.error.detail.orEmpty().contains("permission denied"))

        val emptyStderr = parseExternalEngineStatus(
            CommandCaptureResult(code = 1, out = """{"suppressed":[]}""", err = ""),
        ) as ExternalEngineStatusResult.Failed
        assertEquals(ExternalEngineErrorKind.COMMAND_FAILED, emptyStderr.error.kind)
    }

    @Test
    fun restorePartialReportIsPreservedAndNotMarkedComplete() {
        val result = parseExternalEngineRestore(
            ok(
                """
                {
                  "failed": 1,
                  "outcomes": [
                    {
                      "id": "tricky_store",
                      "kind": "marker",
                      "status": "restored",
                      "reason": "marker_removed_disable_removed",
                      "detail": null
                    },
                    {
                      "id": "oh_my_keymint",
                      "kind": "moved_backup",
                      "status": "conflict",
                      "reason": "target_exists",
                      "detail": null
                    }
                  ]
                }
                """.trimIndent(),
            ),
        ) as ExternalEngineRestoreResult.Success
        assertEquals(1, result.report.failed)
        assertEquals(1, result.report.restoredCount)
        assertFalse(result.report.isCompleteSuccess)
        assertEquals(ExternalRestoreStatus.RESTORED, result.report.outcomes[0].status)
        assertEquals(ExternalRestoreStatus.CONFLICT, result.report.outcomes[1].status)
        assertEquals("target_exists", result.report.outcomes[1].reason)
    }

    @Test
    fun restoreAllRestoredIsCompleteSuccess() {
        val result = parseExternalEngineRestore(
            ok(
                """
                {
                  "failed": 0,
                  "outcomes": [
                    {
                      "id": "tricky_store",
                      "kind": "marker",
                      "status": "restored",
                      "reason": "marker_removed_disable_kept",
                      "detail": "custom disable kept"
                    }
                  ]
                }
                """.trimIndent(),
            ),
        ) as ExternalEngineRestoreResult.Success
        assertTrue(result.report.isCompleteSuccess)
        assertEquals("custom disable kept", result.report.outcomes[0].detail)
    }

    @Test
    fun restoreRejectsInconsistentFailedCount() {
        val missingFailure = parseExternalEngineRestore(
            ok(
                """
                {
                  "failed": 0,
                  "outcomes": [
                    {
                      "id": "oh_my_keymint",
                      "kind": "moved_backup",
                      "status": "conflict",
                      "reason": "target_exists",
                      "detail": null
                    }
                  ]
                }
                """.trimIndent(),
            ),
        ) as ExternalEngineRestoreResult.Failed
        assertEquals(ExternalEngineErrorKind.INCONSISTENT_REPORT, missingFailure.error.kind)

        val inflatedFailure = parseExternalEngineRestore(
            ok(
                """
                {
                  "failed": 2,
                  "outcomes": [
                    {
                      "id": "tricky_store",
                      "kind": "marker",
                      "status": "restored",
                      "reason": "marker_removed_disable_removed",
                      "detail": null
                    }
                  ]
                }
                """.trimIndent(),
            ),
        ) as ExternalEngineRestoreResult.Failed
        assertEquals(ExternalEngineErrorKind.INCONSISTENT_REPORT, inflatedFailure.error.kind)
    }

    @Test
    fun restoreRejectsMalformedOutcomes() {
        val payloads = listOf(
            "not json",
            "{}",
            """{"failed":0}""",
            """{"failed":"0","outcomes":[]}""",
            """{"failed":-1,"outcomes":[]}""",
            """{"failed":0,"outcomes":[{"id":"x"}]}""",
            """{"failed":1,"outcomes":[{"id":"x","kind":"marker","status":"unknown","reason":"r","detail":null}]}""",
            """{"failed":0,"outcomes":[{"id":"x","kind":"marker","status":"restored","reason":"","detail":null}]}""",
        )
        payloads.forEach { payload ->
            val result = parseExternalEngineRestore(ok(payload))
            assertTrue("payload should fail: $payload", result is ExternalEngineRestoreResult.Failed)
            assertEquals(
                ExternalEngineErrorKind.MALFORMED_RESPONSE,
                (result as ExternalEngineRestoreResult.Failed).error.kind,
            )
        }
    }

    @Test
    fun restoreEmptyAndTransportFailuresAreDistinguished() {
        val empty = parseExternalEngineRestore(ok("""{"failed":0,"outcomes":[]}"""))
        assertTrue(empty is ExternalEngineRestoreResult.Success)
        assertTrue((empty as ExternalEngineRestoreResult.Success).report.outcomes.isEmpty())

        val timeout = parseExternalEngineRestore(
            CommandCaptureResult(code = -1, out = "", err = "timeout", timedOut = true),
        ) as ExternalEngineRestoreResult.Failed
        assertEquals(ExternalEngineErrorKind.TIMEOUT, timeout.error.kind)

        val nonzero = parseExternalEngineRestore(
            CommandCaptureResult(code = 2, out = """{"failed":0,"outcomes":[]}""", err = "restore exploded"),
        ) as ExternalEngineRestoreResult.Failed
        assertEquals(ExternalEngineErrorKind.COMMAND_FAILED, nonzero.error.kind)
        assertTrue(nonzero.error.detail.orEmpty().startsWith("exit=2"))
        assertTrue(nonzero.error.detail.orEmpty().contains("restore exploded"))
    }
}
