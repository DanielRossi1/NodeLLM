package nodellm.core

/** Measurement constants for the thread tuner; calibrate on the phone before changing them (see docs/automatic-limits.md). */
object TuningPolicy {
    const val WARMUP_RUNS = 1
    const val MEASURED_RUNS = 3
    const val PROMPT_TOKENS = 128
    const val DECODE_TOKENS = 16
    /** Candidates never exceed this many threads, the same cap as heterogeneous automatic planning. */
    const val MAXIMUM_CANDIDATE_THREADS = ThreadPlanning.MAX_PERFORMANCE_THREADS
    /** A candidate whose coefficient of variation is above this value is rejected as noisy. */
    const val MAX_CV = 0.10
    /** Candidates within this ratio of the best median are a tie; the tie goes to the lower thread count. */
    const val TIE_RATIO = 0.03
    /** A phase needs this many measured candidates to compare (or all of them, when it has fewer); otherwise it keeps the current values. */
    const val MINIMUM_CANDIDATES = 2
    const val BUDGET_MILLIS = 60_000L
}

/** Candidate thread counts derived from the performance cores, never hard-coded for a device. */
object TuningCandidates {
    private fun cores(topology: CpuTopology) = ThreadPlanning.performanceCores(topology).coerceIn(1, TuningPolicy.MAXIMUM_CANDIDATE_THREADS)

    /** Powers of two below the performance cores, plus the cores themselves, ascending and without duplicates. */
    fun decode(topology: CpuTopology): List<Int> {
        val cores = cores(topology)
        val powers = generateSequence(1) { it * 2 }.takeWhile { it < cores }.toList()
        return (powers + cores).distinct().sorted()
    }

    /** Prompt processing is measured with the performance cores and with half of them. */
    fun batch(topology: CpuTopology): List<Int> {
        val cores = cores(topology)
        return listOf(cores, cores / 2).filter { it >= 1 }.distinct()
    }
}
