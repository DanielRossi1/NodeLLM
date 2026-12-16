package nodellm.core

private fun topology(cores: Int) = CpuTopology(listOf(CpuCluster(null, (0 until cores).toList())), cores, true)
private fun evidence(threads: Int, median: Double, accepted: Boolean = true) =
    CandidateEvidence("decode", threads, listOf(median), median, median, 0.0, accepted, if (accepted) null else "noisy")

fun main() {
    // Candidates run from the default downwards and never exceed four threads (no A55 cores in the sweep).
    check(TuningCandidates.decode(topology(4)) == listOf(4, 3) && TuningCandidates.batch(topology(4)) == listOf(4, 2))
    check(TuningCandidates.decode(topology(8)) == listOf(4, 3) && TuningCandidates.batch(topology(8)) == listOf(4, 2))
    check(TuningCandidates.decode(topology(3)) == listOf(3, 2) && TuningCandidates.batch(topology(3)) == listOf(3, 1))
    check(TuningCandidates.decode(topology(2)) == listOf(2) && TuningCandidates.batch(topology(2)) == listOf(2, 1))
    check(TuningCandidates.decode(topology(1)) == listOf(1) && TuningCandidates.batch(topology(1)) == listOf(1))
    val big = CpuTopology(listOf(CpuCluster(2_000_000, listOf(0, 1, 2, 3)), CpuCluster(1_000_000, listOf(4, 5, 6, 7))), 8, true)
    check(TuningCandidates.decode(big) == listOf(4, 3) && TuningCandidates.batch(big) == listOf(4, 2)) { "4+4 candidates" }
    // Budget derivation: 16 benches x 20 s x 125 % = 400 s; the planned bench time (320 s) stays inside six minutes.
    check(TuningPolicy.MAXIMUM_BENCHES == 16 && TuningPolicy.BUDGET_MILLIS == 400_000L) { "budget: ${TuningPolicy.BUDGET_MILLIS}" }
    check(TuningPolicy.MAXIMUM_BENCHES * TuningPolicy.BENCH_MILLIS <= 6 * 60_000L) { "planned bench time within six minutes" }
    check(TuningCandidates.decode(topology(64)).first() == TuningPolicy.MAXIMUM_CANDIDATE_THREADS)
    // Unreadable sysfs: no sweep at all; the plan default is clamp(logicalCpus / 2, 1, 4), never 8 threads on the A55 cores.
    val unreadable = CpuTopologyClassifier.discover({ null }, 8)
    check(TuningCandidates.decode(unreadable).isEmpty() && TuningCandidates.batch(unreadable).isEmpty()) { "unreadable topology skips the sweep" }
    check(ThreadPlanning.decodeThreads(unreadable) == 4 && ThreadPlanning.decodeThreads(CpuTopologyClassifier.discover({ null }, 2)) == 1)
    check(TuningIdentity("d", 1, "m", "cpu", "v", "l").key() != TuningIdentity("d", 1, "m", "cpu", "v", "l").copy(variant = "w").key())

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
