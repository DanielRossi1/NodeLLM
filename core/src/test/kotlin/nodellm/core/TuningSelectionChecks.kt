package nodellm.core

private fun topology(cores: Int) = CpuTopology(listOf(CpuCluster(null, (0 until cores).toList())), cores, true)
private fun evidence(threads: Int, median: Double, accepted: Boolean = true) =
    CandidateEvidence("decode", threads, listOf(median), median, median, 0.0, accepted, if (accepted) null else "noisy")

fun main() {
    check(TuningCandidates.decode(topology(4)) == listOf(1, 2, 4) && TuningCandidates.batch(topology(4)) == listOf(4, 2))
    check(TuningCandidates.decode(topology(8)) == listOf(1, 2, 4, 8) && TuningCandidates.batch(topology(8)) == listOf(8, 4))
    check(TuningCandidates.decode(topology(3)) == listOf(1, 2, 3) && TuningCandidates.batch(topology(3)) == listOf(3, 1))
    check(TuningCandidates.decode(topology(1)) == listOf(1) && TuningCandidates.batch(topology(1)) == listOf(1))
    // Heterogeneous 4+4: only the four performance cores are candidates, the LITTLE cluster never is.
    val big = CpuTopology(listOf(CpuCluster(2_000_000, listOf(0, 1, 2, 3)), CpuCluster(1_000_000, listOf(4, 5, 6, 7))), 8, true)
    check(TuningCandidates.decode(big) == listOf(1, 2, 4) && TuningCandidates.batch(big) == listOf(4, 2)) { "4+4 candidates" }
    check(TuningCandidates.decode(topology(64)).last() == TuningPolicy.MAXIMUM_CANDIDATE_THREADS)

    check(TuningStats.median(listOf(3.0, 1.0, 2.0)) == 2.0 && TuningStats.median(listOf(1.0, 2.0, 3.0, 4.0)) == 2.5)
    check(TuningStats.p90(listOf(5.0, 1.0, 3.0)) == 5.0) { "nearest-rank p90 with three runs is the maximum" }
    check(TuningStats.coefficientOfVariation(listOf(10.0, 10.0, 10.0)) == 0.0 && TuningStats.coefficientOfVariation(listOf(7.0)) == 0.0)
    check(Math.abs(TuningStats.coefficientOfVariation(listOf(1.0, 2.0, 3.0)) - 0.5) < 1e-9)
    check(!TuningStats.evidence("decode", 2, listOf(10.0, 20.0, 10.0)).accepted) { "CV above 10 percent is noisy" }
    check(TuningStats.evidence("decode", 2, listOf(10.0, 10.1, 9.9)).accepted)
    check(!TuningStats.evidence("decode", 2, listOf(10.0, Double.NaN, 10.0)).accepted) { "NaN sample is rejected" }
    check(!TuningStats.evidence("decode", 2, listOf(10.0, 0.0, 10.0)).accepted) { "zero sample is rejected" }
    val infinite = TuningStats.evidence("decode", 2, listOf(10.0, Double.POSITIVE_INFINITY, 10.0))
    check(!infinite.accepted && infinite.samples.all { it.isFinite() }) { "infinite sample is rejected and never kept as evidence" }

    check(TuningSelector.choose(listOf(evidence(1, 5.0), evidence(4, 9.0))) == 4) { "best median wins" }
    check(TuningSelector.choose(listOf(evidence(4, 9.0), evidence(2, 8.8))) == 2) { "within 3 percent ties to fewer threads" }
    check(TuningSelector.choose(listOf(evidence(4, 9.0), evidence(2, 8.5))) == 4) { "outside the tie keeps the faster count" }
    check(TuningSelector.choose(listOf(evidence(4, 9.0, accepted = false), evidence(2, 8.0))) == 2) { "rejected candidates are ignored" }
    check(TuningSelector.choose(listOf(evidence(4, 9.0, accepted = false))) == null) { "no accepted candidate" }
    println("TuningSelectionChecks passed")
}
