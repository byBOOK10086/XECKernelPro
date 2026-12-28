package me.weishu.kernelsu.ui.design.panel

import androidx.compose.foundation.focusable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress

/** Use the same clamping and completion path for keyboard and accessibility actions. */
internal fun adjustFraction(value: Float, requested: Float, onChange: (Float) -> Unit): Boolean {
    if (!requested.isFinite()) return false
    val next = requested.coerceIn(0f, 1f)
    if (next == value) return false
    onChange(next)
    return true
}

internal fun Modifier.adjustableFraction(
    value: Float,
    enabled: Boolean,
    onChange: (Float) -> Unit,
): Modifier = semantics {
    progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f)
    if (enabled) setProgress { adjustFraction(value, it, onChange) } else disabled()
}.onKeyEvent { event ->
    if (!enabled || event.type != KeyEventType.KeyDown) return@onKeyEvent false
    val next = when (event.key) {
        Key.DirectionLeft, Key.DirectionDown -> value - 0.05f
        Key.DirectionRight, Key.DirectionUp -> value + 0.05f
        Key.MoveHome -> 0f
        Key.MoveEnd -> 1f
        else -> return@onKeyEvent false
    }
    adjustFraction(value, next, onChange)
}.focusable(enabled)
