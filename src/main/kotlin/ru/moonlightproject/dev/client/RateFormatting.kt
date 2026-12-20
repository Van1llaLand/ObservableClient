package ru.moonlightproject.dev.client

import java.text.NumberFormat
import java.util.Locale

object RateFormatting {
    private var locale: Locale? = null
    private var formatter: NumberFormat? = null

    fun format(nanos: Double): String {
        if (!nanos.isFinite() || nanos < 0) return "—"
        val current = Locale.getDefault(Locale.Category.FORMAT)
        if (locale != current) {
            locale = current
            formatter = NumberFormat.getNumberInstance(current).apply {
                maximumFractionDigits = 2
                isGroupingUsed = false
            }
        }
        val value: Double
        val unit: String
        when {
            nanos >= 1_000_000 -> { value = nanos / 1_000_000; unit = "ms" }
            nanos >= 1_000 -> { value = nanos / 1_000; unit = "µs" }
            else -> { value = nanos; unit = "ns" }
        }
        return if (value > 0 && value < 0.01) "<${formatter!!.format(0.01)} $unit"
        else "${formatter!!.format(value)} $unit"
    }
}
