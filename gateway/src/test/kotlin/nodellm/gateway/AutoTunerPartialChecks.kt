package nodellm.gateway

import nodellm.core.*

/**
 * Cool CPU at the start of every run; after a bench with a hot (decode, batch) pair the CPU reads [base] + [heat] until the next
 * setThreads, so exactly the runs of that pair end at the end limit.
 */
private class StageHeatHost(private val base: Double, private val heat: Double, private val hotWhen: (Int, Int) -> Boolean,
                            private val rates: Map<Int, Double>) : TuningHost {
    val setCalls = mutableListOf<Pair<Int, Int>>()
    private var decode = 0
    private var batch = 0
    private var hot = false
    var benches = 0
    override fun setThreads(decode: Int, batch: Int) { this.decode = decode; this.batch = batch; hot = false; setCalls += decode to batch }
    override fun bench(promptTokens: Int, decodeTokens: Int): DoubleArray {
        benches++
        hot = hotWhen(decode, batch)
        // Distinct times per run, as real timings are; identical samples would be rejected by the sanity rule.
        val jitter = 1.0 + 0.002 * (benches % 3)
        return doubleArrayOf(promptTokens / 100.0 * 1000 * jitter, promptTokens.toDouble(), decodeTokens / rates.getValue(decode) * 1000 * jitter, decodeTokens.toDouble())
    }
    override fun thermal() = ThermalReading(0, Double.NaN, if (hot) base + heat else base)
    override fun thermalFresh() = ThermalReading(0, Double.NaN, base)
    override fun coolDown(cpuCelsius: Double, limitCelsius: Double, millis: Long) = error("the cool fixture never waits")
}

private val partialTopology = CpuTopology(listOf(CpuCluster(null, listOf(0, 1, 2, 3))), 4, true)
private val partialDecodeRates = mapOf(3 to 8.0, 4 to 7.0)

fun main() {
    // The batch phase reaches the end limit on its first candidate (4 prompt threads at decode 3). Decode 4 and 3 were both measured,
    // so the faster decode count (3) is applied with the sanity and lower-count rules; the prompt count stays at its current value.
    val batchEnd = StageHeatHost(base = 42.0, heat = 38.0, hotWhen = { d, b -> d == 3 && b == 4 }, rates = partialDecodeRates)
    // Each bench takes one fake second, so the measured run time is the bench count.
    val kept = AutoTuner(batchEnd, partialTopology, 4, 2, yielding = { false }, clock = { batchEnd.benches * 1_000L }).run()
    check(kept.state == TuningState.KEPT && kept.stopReason == "thermal:end") { "a thermal stop is kept, not stored: $kept" }
    check(kept.decode == 3 && kept.batch == 2) { "a complete decode comparison is kept before the thermal stop: $kept" }
    check(batchEnd.setCalls.last() == (3 to 2)) { "the kept decode count is the one left in use: ${batchEnd.setCalls.last()}" }
    check(kept.evidence.count { it.phase == "decode" && it.accepted } == 2 && kept.evidence.none { it.phase == "batch" }) {
        "only complete candidates are evidence: ${kept.evidence}"
    }
    check(kept.benches == 2 * TuningPolicy.RUNS_PER_CANDIDATE + 1 && kept.runMillis == 9_000L) { "benches and run time are reported: ${kept.benches} ${kept.runMillis}" }

    // The decode phase reaches the end limit on its second candidate (3 threads): one accepted candidate is no comparison, so the
    // current count stays and nothing is applied.
    val decodeEnd = StageHeatHost(base = 42.0, heat = 38.0, hotWhen = { d, _ -> d == 3 }, rates = partialDecodeRates)
    val single = AutoTuner(decodeEnd, partialTopology, 4, 2, yielding = { false }, clock = { decodeEnd.benches * 1_000L }).run()
    check(single.state == TuningState.KEPT && single.stopReason == "thermal:end" && single.decode == 4 && single.batch == 2) {
        "one measured candidate is not a comparison: $single"
    }
    check(decodeEnd.setCalls.last() == (4 to 2) && single.evidence.count { it.phase == "decode" } == 1) { "current counts restored: ${decodeEnd.setCalls.last()}" }

    println("AutoTuner partial checks passed: a thermal stop after a complete decode comparison keeps the faster decode count, one candidate keeps the current count")
}
