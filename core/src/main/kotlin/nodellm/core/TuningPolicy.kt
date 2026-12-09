package nodellm.core

/** Measurement constants for the thread tuner; calibrate on the phone before changing them (see docs/automatic-limits.md). */
object TuningPolicy {
    const val WARMUP_RUNS = 1
    const val MEASURED_RUNS = 3
    const val PROMPT_TOKENS = 128
    const val DECODE_TOKENS = 16
    /**
     * Candidates never exceed this many threads: the measured phone stops gaining at its four big cores and the A55 cores slow
     * decode down. Lower than the planning cap on purpose: a default above it is kept, never swept.
     */
    const val MAXIMUM_CANDIDATE_THREADS = 4
    /**
     * Revision of the candidate set and order, part of every cache key: results measured with another candidate policy are never
     * served. 2 = capped at 4 threads, descending from the default, no sweep on an unreadable topology.
     */
    const val CANDIDATE_REVISION = 2
    /** A candidate whose coefficient of variation is above this value is rejected as noisy. */
    const val MAX_CV = 0.10
    /** Candidates within this ratio of the best median are a tie; the tie goes to the lower thread count. */
    const val TIE_RATIO = 0.03
    /** A phase needs this many measured candidates to compare (or all of them, when it has fewer); otherwise it keeps the current values. */
    const val MINIMUM_CANDIDATES = 2
    const val BUDGET_MILLIS = 60_000L
}

/**
 * Candidate thread counts derived from the performance cores, never hard-coded for a device. Candidates run from the default
 * downwards (4, 3, 2), so a sweep cut short by the budget or a thermal stop has still measured the default first. An unreadable
 * topology gives no candidates: the sweep is skipped and the planned default stays (testing 8 threads on the A55 cores is harmful).
 */
object TuningCandidates {
    private fun cores(topology: CpuTopology) = ThreadPlanning.performanceCores(topology).coerceIn(1, TuningPolicy.MAXIMUM_CANDIDATE_THREADS)

    fun decode(topology: CpuTopology): List<Int> {
        if (!topology.discovered) return emptyList()
        val cores = cores(topology)
        return if (cores >= 2) (cores downTo 2).toList() else listOf(1)
    }

    /** Prompt processing is measured with the performance cores and with half of them. */
    fun batch(topology: CpuTopology): List<Int> {
        if (!topology.discovered) return emptyList()
        val cores = cores(topology)
        return listOf(cores, cores / 2).filter { it >= 1 }.distinct()
    }
}
