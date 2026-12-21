package nodellm.gateway

import kotlin.math.log10
import kotlin.math.sqrt

/** Level of PCM16 audio in dBFS. The segmenter and the hands-free level report share it, so both read the same number. */
object AudioLevel {
    /** Level of digital silence (and the floor of every level). */
    const val SILENCE_DB = -120.0

    fun sumSquares(samples: ShortArray): Double {
        var sum = 0.0
        for (sample in samples) sum += sample.toDouble() * sample
        return sum
    }

    /** RMS level in dBFS of [count] samples whose squares add up to [sumSquares]; floored at [SILENCE_DB]. */
    fun dbfs(sumSquares: Double, count: Int): Double {
        if (count == 0 || sumSquares <= 0.0) return SILENCE_DB
        val rms = sqrt(sumSquares / count)
        return (20 * log10(rms / 32768.0)).coerceAtLeast(SILENCE_DB)
    }
}

/**
 * Throttles the microphone level for the page: at most [MAXIMUM_REPORTS_PER_SECOND] reports per second. Each report is the level
 * of every sample since the previous report, so a short peak between two reports is not lost. The first chunk is reported at
 * once. Time is passed in by the caller (nanoseconds), so the throttle is deterministic in checks. Not thread-safe.
 */
class LevelReporter(private val intervalNanos: Long = INTERVAL_NANOS) {
    private var reported = false
    private var lastReportNanos = 0L
    private var sumSquares = 0.0
    private var count = 0

    /** Accepts [chunk] at [nowNanos]; returns the level in dBFS when a report is due, otherwise null. */
    fun accept(chunk: ShortArray, nowNanos: Long): Double? {
        sumSquares += AudioLevel.sumSquares(chunk)
        count += chunk.size
        if (count == 0) return null
        if (reported && nowNanos - lastReportNanos < intervalNanos) return null
        val level = AudioLevel.dbfs(sumSquares, count)
        reported = true; lastReportNanos = nowNanos; sumSquares = 0.0; count = 0
        return level
    }

    /** Forgets the window and the last report: the next chunk is reported at once. */
    fun reset() { reported = false; sumSquares = 0.0; count = 0 }

    companion object {
        const val MAXIMUM_REPORTS_PER_SECOND = 10
        const val INTERVAL_NANOS = 1_000_000_000L / MAXIMUM_REPORTS_PER_SECOND
    }
}
