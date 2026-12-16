package nodellm.core

/** Measurement constants for the thread tuner; calibrate on the phone before changing them (see docs/automatic-limits.md). */
object TuningPolicy {
    const val WARMUP_RUNS = 1
    const val MEASURED_RUNS = 3
    const val PROMPT_TOKENS = 128
    const val DECODE_TOKENS = 16
    /** Benches one candidate runs: its warm-up runs plus its measured runs. */
    const val RUNS_PER_CANDIDATE = WARMUP_RUNS + MEASURED_RUNS
    /**
     * Candidates never exceed this many threads: the measured phone stops gaining at its four big cores and the A55 cores slow
     * decode down. Lower than the planning cap on purpose: a default above it is kept, never swept.
     */
    const val MAXIMUM_CANDIDATE_THREADS = 4
    /**
     * Decode candidates per sweep: the default and the next lower count. A third, two-thread candidate was dropped because the
     * phone's four big cores gain least from it, and its bench time (about 80 s) pushed a full sweep past six minutes.
     */
    const val MAXIMUM_DECODE_CANDIDATES = 2
    /** Prompt candidates per sweep: the performance cores and half of them. */
    const val MAXIMUM_BATCH_CANDIDATES = 2
    /**
     * Revision of the candidate set and order, part of every cache key: results measured with another candidate policy are never
     * served. 3 = two decode candidates (default and one lower), two prompt candidates, capped at 4 threads, no sweep on an
     * unreadable topology.
     */
    const val CANDIDATE_REVISION = 3
    /** A candidate whose coefficient of variation is above this value is rejected as noisy. */
    const val MAX_CV = 0.10
    /** Candidates within this ratio of the best median are a tie; the tie goes to the lower thread count. */
    const val TIE_RATIO = 0.03
    /** A phase needs this many measured candidates to compare (or all of them, when it has fewer); otherwise it keeps the current values. */
    const val MINIMUM_CANDIDATES = 2
    /** Most benches in one full sweep: both phases at their candidate maxima, each candidate running [RUNS_PER_CANDIDATE] benches (16). */
    const val MAXIMUM_BENCHES = (MAXIMUM_DECODE_CANDIDATES + MAXIMUM_BATCH_CANDIDATES) * RUNS_PER_CANDIDATE
    /** Planned duration of one bench on the phone: 16 to 20 s observed on the Dec 2026 run; the planning value is 20 s. */
    const val BENCH_MILLIS = 20_000L
    /** Margin over the planned bench time, in percent: a bench 25 % slower than planned still fits a full sweep. */
    const val BUDGET_MARGIN_PERCENT = 125L
    /**
     * Measured benchmark time for the whole sweep, both phases; cool-down waits are not counted (they have their own cap,
     * TuningThermal.COOL_WAIT_MILLIS). Derivation: [MAXIMUM_BENCHES] x [BENCH_MILLIS] x 125 % = 16 x 20 s x 1.25 = 400 s.
     * The planned bench time alone is 320 s (5 min 20 s), inside the six-minute limit for a sweep.
     */
    const val BUDGET_MILLIS = MAXIMUM_BENCHES * BENCH_MILLIS * BUDGET_MARGIN_PERCENT / 100L
}

/**
 * Candidate thread counts derived from the performance cores, never hard-coded for a device. Candidates run from the default
 * downwards (4, 3 for decode; 4, 2 for prompt), so a sweep cut short by the budget or a thermal stop has still measured the default
 * first. An unreadable topology gives no candidates: the sweep is skipped and the planned default stays (testing 8 threads on the A55 cores is harmful).
 */
object TuningCandidates {
    private fun cores(topology: CpuTopology) = ThreadPlanning.performanceCores(topology).coerceIn(1, TuningPolicy.MAXIMUM_CANDIDATE_THREADS)

    fun decode(topology: CpuTopology): List<Int> {
        if (!topology.discovered) return emptyList()
        val cores = cores(topology)
        return if (cores >= 2) (cores downTo 2).take(TuningPolicy.MAXIMUM_DECODE_CANDIDATES).toList() else listOf(1)
    }

    /** Prompt processing is measured with the performance cores and with half of them. */
    fun batch(topology: CpuTopology): List<Int> {
        if (!topology.discovered) return emptyList()
        val cores = cores(topology)
        return listOf(cores, cores / 2).filter { it >= 1 }.distinct().take(TuningPolicy.MAXIMUM_BATCH_CANDIDATES)
    }
}
