package nodellm.android

import kotlin.math.ceil

/** Summary statistics over repeated runs. P90 uses the nearest-rank method, so with five runs it equals the maximum. */
object BenchStats {
    fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2
    }

    fun p90(values: List<Double>): Double {
        val sorted = values.sorted()
        return sorted[ceil(0.9 * sorted.size).toInt() - 1]
    }

    fun summary(values: List<Double>): Map<String, Double> =
        mapOf("median" to median(values), "p90" to p90(values), "min" to values.min(), "max" to values.max())
}
