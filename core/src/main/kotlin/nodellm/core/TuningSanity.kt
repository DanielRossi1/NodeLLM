package nodellm.core

/**
 * Plausibility rules for a finished decode sweep. A failing sweep is not stored: the values in use stay and the
 * reason is shown on the status page with the candidates' evidence.
 */
object TuningSanity {
    /** Generous upper bound on DRAM bandwidth for a single read of all weights per token. A sanity ceiling, not a device measurement. */
    const val BANDWIDTH_CEILING_BYTES_PER_SECOND = 100.0e9

    /** Null when the decode sweep is plausible; otherwise a short reason ("implausible-speed", "identical-samples", "not-faster-than-default"). */
    fun decodeProblem(evidence: List<CandidateEvidence>, chosen: Int, defaultThreads: Int, weightBytes: Long): String? {
        val decode = evidence.filter { it.phase == "decode" && it.accepted }
        val ceiling = if (weightBytes > 0) BANDWIDTH_CEILING_BYTES_PER_SECOND / weightBytes else Double.POSITIVE_INFINITY
        if (decode.any { it.median > ceiling || it.samples.any { sample -> sample > ceiling } }) return "implausible-speed"
        if (decode.any { it.samples.size >= 2 && it.samples.all { sample -> sample == it.samples[0] } }) return "identical-samples"
        val winner = decode.firstOrNull { it.threads == chosen }
        val default = decode.firstOrNull { it.threads == defaultThreads }
        if (winner != null && default != null && chosen != defaultThreads && winner.median < default.median * (1 + TuningPolicy.TIE_RATIO)) {
            return "not-faster-than-default"
        }
        return null
    }

    /**
     * A thread count below the current one needs a measured advantage over the current count beyond [TuningPolicy.TIE_RATIO].
     * An unmeasured or rejected current count shows no advantage. Null when the choice may stand.
     */
    fun lowerProblem(evidence: List<CandidateEvidence>, phase: String, chosen: Int, current: Int): String? {
        if (chosen >= current) return null
        val winner = evidence.firstOrNull { it.phase == phase && it.accepted && it.threads == chosen }
        val kept = evidence.firstOrNull { it.phase == phase && it.accepted && it.threads == current }
        return if (winner != null && kept != null && winner.median > kept.median * (1 + TuningPolicy.TIE_RATIO)) null else "lower-without-advantage"
    }
}
