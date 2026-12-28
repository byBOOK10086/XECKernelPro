package me.weishu.kernelsu.ui.screen.settings

/** A failed sample may retain the last observation, never its validity or proof. */
data class DiagnosticReading<T>(
    val generation: Long = 0,
    val sample: T? = null,
    val current: Boolean = false,
    val failed: Boolean = false,
    val summary: String? = null,
    val proofAtMs: Long? = null,
) {
    fun invalidate() = DiagnosticReading(generation + 1, sample)

    fun complete(request: Long, value: T?): DiagnosticReading<T> = when {
        request != generation -> this
        value == null -> copy(current = false, failed = true, summary = null, proofAtMs = null)
        else -> DiagnosticReading(generation, value, current = true)
    }

    fun withProof(request: Long, text: String, atMs: Long): DiagnosticReading<T> =
        if (current && request == generation) copy(summary = text, proofAtMs = atMs) else this
}
