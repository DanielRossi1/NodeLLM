package nodellm.core

/**
 * Real-time admission of the thread sweep by free RAM, replacing a fixed MemAvailable threshold. The sweep needs
 * [requiredBytes] = a safety margin scaled to the device's MemTotal ([marginBytes]) + the bench's own need, and it is ready only when the trailing window of MemAvailable
 * samples shows that headroom held: at least [MIN_SAMPLES] samples spanning at least [MIN_SPAN_MILLIS], every sample at or
 * above the requirement (so the newest one is too), and no fall faster than [MAX_FALL_BYTES_PER_10_SECONDS]. A single sample
 * is never enough, a dip stays in the window until it ages out, and an unknown reading ([observe] with a negative value)
 * resets the window. The caller's own poll feeds it; this class starts no thread and keeps no clock.
 */
class SweepMemoryReadiness {
    private class Sample(val atMillis: Long, val availableBytes: Long)

    /** The first condition that keeps the sweep waiting, in the order [observe] checks them; [NONE] when it is ready. */
    enum class Hold { NONE, UNKNOWN_READING, TOO_FEW_SAMPLES, SPAN_TOO_SHORT, BELOW_REQUIRED, FALLING_TOO_FAST }

    /**
     * Verdict of one poll. [availableBytes] and [requiredBytes] are in bytes (a negative reading is unknown). The remaining fields
     * describe the window for diagnostics only and never change [ready]: [windowSamples] is its size after this poll,
     * [newestAgeMillis] how old the newest sample is (-1 when there is none), [spanMillis] the time between its oldest and newest
     * sample, and [worstFallBytesPer10Seconds] the oldest-to-newest fall scaled to 10 s (0 when MemAvailable did not fall).
     */
    data class Verdict(
        val ready: Boolean,
        val availableBytes: Long,
        val requiredBytes: Long,
        val hold: Hold,
        val windowSamples: Int = 0,
        val newestAgeMillis: Long = -1L,
        val spanMillis: Long = 0L,
        val worstFallBytesPer10Seconds: Long = 0L,
    ) {
        /** One log-ready line: the hold reason, the numbers it was decided on, in MiB and seconds. */
        fun describe(): String = "hold=$hold available=${mib(availableBytes)}MiB required=${mib(requiredBytes)}MiB " +
            "newestAge=${newestAgeMillis / 1000}s window=$windowSamples samples/${spanMillis / 1000}s " +
            "worstFall=${mib(worstFallBytesPer10Seconds)}MiB/10s"

        private fun mib(bytes: Long): Long = if (bytes < 0) bytes else bytes shr 20
    }

    private val window = ArrayDeque<Sample>()

    /** Forgets every sample, e.g. while a model load moves MemAvailable for reasons the bench does not share. */
    fun clear() = window.clear()

    /** Records one poll taken at [nowMillis] and returns whether the sweep may start now, and why not when it may not. */
    fun observe(nowMillis: Long, availableBytes: Long, benchNeedBytes: Long, totalBytes: Long = -1L): Verdict {
        val required = requiredBytes(benchNeedBytes, totalBytes)
        if (availableBytes < 0) {
            window.clear()
            return Verdict(ready = false, availableBytes = availableBytes, requiredBytes = required, hold = Hold.UNKNOWN_READING)
        }
        window.addLast(Sample(nowMillis, availableBytes))
        while (window.isNotEmpty() && nowMillis - window.first().atMillis > WINDOW_MILLIS) window.removeFirst()
        val hold = holdFor(required)
        val oldest = window.first()
        val newest = window.last()
        val span = newest.atMillis - oldest.atMillis
        return Verdict(
            ready = hold == Hold.NONE, availableBytes = availableBytes, requiredBytes = required, hold = hold,
            windowSamples = window.size, newestAgeMillis = nowMillis - newest.atMillis, spanMillis = span,
            worstFallBytesPer10Seconds = if (span > 0) maxOf(0L, oldest.availableBytes - newest.availableBytes) * MIN_SPAN_MILLIS / span else 0L,
        )
    }

    /** The first unmet condition for the non-empty window, in the order the rules are stated; [Hold.NONE] when all hold. */
    private fun holdFor(required: Long): Hold {
        if (window.size < MIN_SAMPLES) return Hold.TOO_FEW_SAMPLES
        val oldest = window.first()
        val newest = window.last()
        val span = newest.atMillis - oldest.atMillis
        if (span < MIN_SPAN_MILLIS) return Hold.SPAN_TOO_SHORT
        if (window.any { it.availableBytes < required }) return Hold.BELOW_REQUIRED
        // A fall of F bytes over the span is F * 10 s / span per 10 s; the comparison stays in integers.
        val fall = oldest.availableBytes - newest.availableBytes
        return if (fall * MIN_SPAN_MILLIS <= MAX_FALL_BYTES_PER_10_SECONDS * span) Hold.NONE else Hold.FALLING_TOO_FAST
    }

    companion object {
        /** Smallest margin of free RAM kept above the bench need; equal to the post-bench margin ([TuningGate.MIN_AVAILABLE_BYTES]). */
        const val MIN_MARGIN_BYTES = 400L shl 20
        /** The margin grows with the device: this share of MemTotal, in percent, when it exceeds [MIN_MARGIN_BYTES]. */
        const val MARGIN_PERCENT_OF_TOTAL = 5L
        /**
         * Bench need used by the host. The sweep benchmarks the model that is ALREADY loaded, so its weights and KV cache are resident
         * and only the bench's own working memory is extra. No per-bench figure reaches the tuner (the compute buffer of the loaded
         * plan is not exposed to it), so this is a conservative default for that working memory; the post-bench check
         * ([TuningGate.hasMargin]) and [MemoryPressure] still abort a sweep that really squeezes the phone. Replace it only with a
         * measured value.
         */
        const val BENCH_NEED_BYTES = 256L shl 20
        /** Wait spent below the requirement after which the sweep ends as kept ([MEMORY_STOP_REASON]); re-tune stays manual. */
        const val WAIT_CAP_MILLIS = 10L * 60_000L
        /** Stop reason recorded when the free-memory wait outlasts [WAIT_CAP_MILLIS]. */
        const val MEMORY_STOP_REASON = "memory:below-required"
        const val MIN_SAMPLES = 4
        const val MIN_SPAN_MILLIS = 10_000L
        /** Samples older than this are dropped, so a dip ages out and a recovered reading can start the sweep. */
        const val WINDOW_MILLIS = 30_000L
        const val MAX_FALL_BYTES_PER_10_SECONDS = 64L shl 20

        /** Margin kept above the bench: [MARGIN_PERCENT_OF_TOTAL] of [totalBytes], at least [MIN_MARGIN_BYTES]; an unknown total gives the minimum. */
        fun marginBytes(totalBytes: Long): Long = maxOf(MIN_MARGIN_BYTES, maxOf(0L, totalBytes) / 100 * MARGIN_PERCENT_OF_TOTAL)

        /** Free RAM a bench of [benchNeedBytes] requires on a device with [totalBytes] of RAM; a negative need counts as zero. */
        fun requiredBytes(benchNeedBytes: Long, totalBytes: Long = -1L): Long = marginBytes(totalBytes) + maxOf(0L, benchNeedBytes)
    }
}
