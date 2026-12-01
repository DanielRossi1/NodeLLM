package nodellm.core

/** Chooses among accepted candidates: highest median wins, and any candidate within [TuningPolicy.TIE_RATIO] ties to fewer threads. */
object TuningSelector {
    fun choose(evidence: List<CandidateEvidence>): Int? {
        val accepted = evidence.filter { it.accepted }
        val best = accepted.maxOfOrNull { it.median } ?: return null
        return accepted.filter { it.median >= best * (1 - TuningPolicy.TIE_RATIO) }.minOf { it.threads }
    }
}
