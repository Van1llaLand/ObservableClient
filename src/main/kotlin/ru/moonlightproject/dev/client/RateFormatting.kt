package ru.moonlightproject.dev.client

import java.util.Locale
import kotlin.math.abs

/** Formats raw profiler nanoseconds per tick without erasing small non-zero timings. */
object RateFormatting {
    fun format(nanosPerTick: Double): String {
        if (!nanosPerTick.isFinite()) return "—"
        if (nanosPerTick == 0.0) return "0 ns/t"

        val absolute = abs(nanosPerTick)
        val (value, unit) = when {
            absolute < 1_000.0 -> nanosPerTick to "ns/t"
            absolute < 1_000_000.0 -> nanosPerTick / 1_000.0 to "µs/t"
            else -> nanosPerTick / 1_000_000.0 to "ms/t"
        }
        val rounded = "%.2f".format(Locale.ROOT, value)
        if (rounded.toDoubleOrNull() == 0.0) return "<0.01 $unit"
        return "$rounded $unit"
    }
}
