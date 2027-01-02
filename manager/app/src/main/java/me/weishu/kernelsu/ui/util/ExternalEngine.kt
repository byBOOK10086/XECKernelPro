package me.weishu.kernelsu.ui.util

import org.json.JSONArray
import org.json.JSONObject

enum class ExternalEngineKind(val wireName: String) {
    MARKER("marker"),
    MOVED_BACKUP("moved_backup"),
    ;

    companion object {
        fun fromWire(value: String): ExternalEngineKind? = entries.firstOrNull { it.wireName == value }
    }
}

enum class ExternalRestoreStatus(val wireName: String) {
    RESTORED("restored"),
    CONFLICT("conflict"),
    FAILED("failed"),
    ;

    companion object {
        fun fromWire(value: String): ExternalRestoreStatus? = entries.firstOrNull { it.wireName == value }
    }
}

data class SuppressedExternalEngine(
    val id: String,
    val kind: ExternalEngineKind,
    val moduleDir: String,
    val disablePath: String?,
    val markerPath: String?,
    val backupPath: String?,
    val restorable: Boolean,
)

data class ExternalRestoreOutcome(
    val id: String,
    val kind: ExternalEngineKind,
    val status: ExternalRestoreStatus,
    val reason: String,
    val detail: String?,
)

data class ExternalRestoreReport(
    val failed: Int,
    val outcomes: List<ExternalRestoreOutcome>,
) {
    val restoredCount: Int get() = outcomes.count { it.status == ExternalRestoreStatus.RESTORED }
    val isCompleteSuccess: Boolean
        get() = failed == 0 && outcomes.all { it.status == ExternalRestoreStatus.RESTORED }
}

enum class ExternalEngineErrorKind {
    TIMEOUT,
    COMMAND_FAILED,
    MALFORMED_RESPONSE,
    INCONSISTENT_REPORT,
}

data class ExternalEngineError(
    val kind: ExternalEngineErrorKind,
    val detail: String? = null,
)

sealed interface ExternalEngineStatusResult {
    data class Available(val suppressed: List<SuppressedExternalEngine>) : ExternalEngineStatusResult
    data class Failed(val error: ExternalEngineError) : ExternalEngineStatusResult
}

sealed interface ExternalEngineRestoreResult {
    data class Success(val report: ExternalRestoreReport) : ExternalEngineRestoreResult
    data class Failed(val error: ExternalEngineError) : ExternalEngineRestoreResult
}

private const val STATUS_TIMEOUT_MS = 30_000L
private const val RESTORE_TIMEOUT_MS = 90_000L
private const val DETAIL_LIMIT = 240

private class ExternalEnginePayloadException(
    val errorKind: ExternalEngineErrorKind,
    message: String,
) : Exception(message)

private fun malformed(message: String): Nothing =
    throw ExternalEnginePayloadException(ExternalEngineErrorKind.MALFORMED_RESPONSE, message)

private fun inconsistent(message: String): Nothing =
    throw ExternalEnginePayloadException(ExternalEngineErrorKind.INCONSISTENT_REPORT, message)

private fun JSONObject.requiredString(key: String): String {
    val value = opt(key)
    if (value is String && value.isNotBlank()) return value
    malformed("missing or empty $key")
}

private fun JSONObject.optionalString(key: String): String? {
    if (!has(key) || isNull(key)) return null
    val value = opt(key)
    if (value is String) return value
    malformed("$key is not a string")
}

private fun JSONObject.requiredBoolean(key: String): Boolean {
    val value = opt(key)
    if (value is Boolean) return value
    malformed("$key is not a boolean")
}

private fun JSONObject.requiredArray(key: String): JSONArray {
    val value = opt(key)
    if (value is JSONArray) return value
    malformed("missing $key array")
}

private fun parseStatusPayload(out: String): List<SuppressedExternalEngine> {
    val root = try {
        JSONObject(out)
    } catch (error: Exception) {
        malformed("invalid JSON: ${error.message}")
    }
    val array = root.requiredArray("suppressed")
    val records = ArrayList<SuppressedExternalEngine>(array.length())
    for (index in 0 until array.length()) {
        val item = array.opt(index)
        if (item !is JSONObject) malformed("suppressed[$index] is not an object")
        val kind = ExternalEngineKind.fromWire(item.requiredString("kind"))
            ?: malformed("suppressed[$index].kind is unknown")
        records += SuppressedExternalEngine(
            id = item.requiredString("id"),
            kind = kind,
            moduleDir = item.requiredString("module_dir"),
            disablePath = item.optionalString("disable_path"),
            markerPath = item.optionalString("marker_path"),
            backupPath = item.optionalString("backup_path"),
            restorable = item.requiredBoolean("restorable"),
        )
    }
    return records
}

private fun parseRestorePayload(out: String): ExternalRestoreReport {
    val root = try {
        JSONObject(out)
    } catch (error: Exception) {
        malformed("invalid JSON: ${error.message}")
    }
    val failedValue = root.opt("failed")
    val failed = failedValue as? Int ?: malformed("failed is not an integer")
    if (failed < 0) malformed("failed is negative")
    val array = root.requiredArray("outcomes")
    val outcomes = ArrayList<ExternalRestoreOutcome>(array.length())
    for (index in 0 until array.length()) {
        val item = array.opt(index)
        if (item !is JSONObject) malformed("outcomes[$index] is not an object")
        val kind = ExternalEngineKind.fromWire(item.requiredString("kind"))
            ?: malformed("outcomes[$index].kind is unknown")
        val status = ExternalRestoreStatus.fromWire(item.requiredString("status"))
            ?: malformed("outcomes[$index].status is unknown")
        outcomes += ExternalRestoreOutcome(
            id = item.requiredString("id"),
            kind = kind,
            status = status,
            reason = item.requiredString("reason"),
            detail = item.optionalString("detail"),
        )
    }
    val report = ExternalRestoreReport(failed = failed, outcomes = outcomes)
    val expectedFailed = outcomes.count { it.status != ExternalRestoreStatus.RESTORED }
    if (failed != expectedFailed) {
        inconsistent("failed=$failed but outcomes report $expectedFailed non-restored item(s)")
    }
    return report
}

private fun sanitizeDetail(vararg candidates: String): String? =
    candidates.asSequence()
        .map { it.trim() }
        .firstOrNull { it.isNotEmpty() }
        ?.replace(Regex("\\s+"), " ")
        ?.take(DETAIL_LIMIT)

private fun captureError(
    result: CommandCaptureResult,
    exitCodeOnFailure: Boolean = false,
): ExternalEngineError? {
    if (result.timedOut) {
        return ExternalEngineError(
            ExternalEngineErrorKind.TIMEOUT,
            sanitizeDetail(result.err, result.out),
        )
    }
    if (result.code != 0) {
        val raw = sanitizeDetail(result.err, result.out)
        val detail = if (exitCodeOnFailure) {
            listOfNotNull("exit=${result.code}", raw).joinToString(": ")
        } else {
            raw
        }
        return ExternalEngineError(ExternalEngineErrorKind.COMMAND_FAILED, detail)
    }
    return null
}

internal fun parseExternalEngineStatus(result: CommandCaptureResult): ExternalEngineStatusResult {
    captureError(result)?.let { return ExternalEngineStatusResult.Failed(it) }
    return try {
        ExternalEngineStatusResult.Available(parseStatusPayload(result.out))
    } catch (error: ExternalEnginePayloadException) {
        ExternalEngineStatusResult.Failed(ExternalEngineError(error.errorKind, error.message))
    } catch (error: Exception) {
        ExternalEngineStatusResult.Failed(
            ExternalEngineError(ExternalEngineErrorKind.MALFORMED_RESPONSE, error.message),
        )
    }
}

internal fun parseExternalEngineRestore(result: CommandCaptureResult): ExternalEngineRestoreResult {
    captureError(result, exitCodeOnFailure = true)?.let { return ExternalEngineRestoreResult.Failed(it) }
    return try {
        ExternalEngineRestoreResult.Success(parseRestorePayload(result.out))
    } catch (error: ExternalEnginePayloadException) {
        ExternalEngineRestoreResult.Failed(ExternalEngineError(error.errorKind, error.message))
    } catch (error: Exception) {
        ExternalEngineRestoreResult.Failed(
            ExternalEngineError(ExternalEngineErrorKind.MALFORMED_RESPONSE, error.message),
        )
    }
}

/**
 * 查询被内置引擎压制的外部 TEE 引擎。任何超时、非零退出或畸形响应都按失败返回，
 * 不把不完整的输出当成"没有压制项"。
 */
fun querySuppressedExternalEngines(): ExternalEngineStatusResult {
    val result = runCatching {
        captureKsudResult("builtin external status", timeoutMs = STATUS_TIMEOUT_MS)
    }.getOrElse { error ->
        return ExternalEngineStatusResult.Failed(
            ExternalEngineError(ExternalEngineErrorKind.COMMAND_FAILED, sanitizeDetail(error.message.orEmpty())),
        )
    }
    return parseExternalEngineStatus(result)
}

/**
 * 恢复全部可安全恢复的外部引擎。恢复不会关闭内置引擎；有冲突或失败时返回逐项结果，
 * 由调用方按 `failed > 0` 展示为部分完成，而不是整体成功。
 */
fun restoreSuppressedExternalEngines(): ExternalEngineRestoreResult {
    val result = runCatching {
        captureKsudResult("builtin external restore", timeoutMs = RESTORE_TIMEOUT_MS)
    }.getOrElse { error ->
        return ExternalEngineRestoreResult.Failed(
            ExternalEngineError(ExternalEngineErrorKind.COMMAND_FAILED, sanitizeDetail(error.message.orEmpty())),
        )
    }
    return parseExternalEngineRestore(result)
}
