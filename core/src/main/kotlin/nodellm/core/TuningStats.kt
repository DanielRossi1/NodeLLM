package nodellm.core

import kotlin.math.ceil
import kotlin.math.sqrt

/** Summary of one candidate's throughput samples (tokens per second, higher is better). */
data class CandidateEvidence(val phase: String, val threads: Int, val samples: List<Double>, val median: Double,
                             val p90: Double, val cv: Double, val accepted: Boolean, val reason: String?)

object TuningStats {
    /** Median of a non-empty list of finite samples. */
    fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2
    }

    /** Nearest-rank 90th percentile: with three runs this is the largest sample. */
    fun p90(values: List<Double>): Double {
        val sorted = values.sorted()
        return sorted[(ceil(0.9 * sorted.size).toInt() - 1).coerceIn(0, sorted.size - 1)]
    }

    /** Sample standard deviation divided by the mean; 0 for a single sample. */
    fun coefficientOfVariation(values: List<Double>): Double {
        if (values.size < 2) return 0.0
        val mean = values.average()
        val variance = values.sumOf { (it - mean) * (it - mean) } / (values.size - 1)
        return sqrt(variance) / mean
    }

    /** Evidence for one candidate: NaN, zero or negative samples and a CV above [TuningPolicy.MAX_CV] reject it. */
    fun evidence(phase: String, threads: Int, samples: List<Double>): CandidateEvidence {
        // Only finite samples are kept as evidence: JSON cannot carry NaN or Infinity, and the status page serialises them.
        val finite = samples.filter { it.isFinite() }
        val usable = samples.isNotEmpty() && finite.size == samples.size && samples.all { it > 0 }
        if (!usable) return CandidateEvidence(phase, threads, finite, 0.0, 0.0, 0.0, false, "invalid sample")
        val cv = coefficientOfVariation(samples)
        val rejected = cv > TuningPolicy.MAX_CV
        return CandidateEvidence(phase, threads, samples, median(samples), p90(samples), cv, !rejected, if (rejected) "noisy" else null)
    }
}
