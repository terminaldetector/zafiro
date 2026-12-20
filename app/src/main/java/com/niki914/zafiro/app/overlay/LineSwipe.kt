package com.niki914.zafiro.app.overlay

import kotlin.math.abs

internal enum class LineSwipe { Next, Previous, Brief, Silence }

// Distances in dp. Leave taps, diagonal drags and slow repositioning alone.
internal fun lineSwipe(dx: Float, dy: Float, durationMs: Long): LineSwipe? {
    if (durationMs !in 1..650) return null
    return when {
        abs(dx) >= 48 && abs(dx) >= 2 * abs(dy) ->
            if (dx < 0) LineSwipe.Next else LineSwipe.Previous
        abs(dy) >= 36 && abs(dy) >= 2 * abs(dx) ->
            if (dy < 0) LineSwipe.Brief else LineSwipe.Silence
        else -> null
    }
}
