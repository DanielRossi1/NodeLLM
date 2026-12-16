package nodellm.gateway

import nodellm.core.*

/** Synthetic host: rates in tokens per second per thread count; [noisy] alternates decode times to create variance. */
private class FakeHost(private val decodeRate: Map<Int, Double>, private val prefillRate: Map<Int, Double>,
                       private val onBench: (Int) -> Unit = {}, private val noisy: Boolean = false) : TuningHost {
    var decode = 0; var batch = 0; var reading = ThermalReading(0, Double.NaN, null)
    /** Degrees added per measured run on top of a 40 °C start, to model a device that heats under the sweep. */
    var warming = 0.0
    val setCalls = mutableListOf<Pair<Int, Int>>(); val benches = mutableListOf<Pair<Int, Int>>()
    override fun setThreads(decode: Int, batch: Int) { this.decode = decode; this.batch = batch; setCalls += decode to batch }
    override fun bench(promptTokens: Int, decodeTokens: Int): DoubleArray {
        benches += decode to batch
        onBench(benches.size)
        // Real timings never repeat exactly; a tiny run-dependent spread keeps the fake samples distinct.
        val jitter = (if (noisy && benches.size % 2 == 0) 2.0 else 1.0) * (1.0 + 0.002 * (benches.size % 3))
        val decodeMs = decodeTokens / decodeRate.getValue(decode) * 1000 * jitter
        val promptMs = promptTokens / prefillRate.getValue(batch) * 1000 * jitter
        return doubleArrayOf(promptMs, promptTokens.toDouble(), decodeMs, decodeTokens.toDouble())
    }
    override fun thermal() = if (warming > 0) ThermalReading(0, Double.NaN, 40.0 + warming * benches.size) else reading
    override fun coolDown(cpuCelsius: Double, limitCelsius: Double, millis: Long) = error("the fake host never waits between candidates")
    var pressed: () -> Boolean = { false }
    override fun memoryPressure() = pressed()
}

private val topology = CpuTopology(listOf(CpuCluster(null, listOf(0, 1, 2, 3))), 4, true)
private val decodeRates = mapOf(1 to 5.0, 2 to 9.0, 3 to 8.0, 4 to 7.0)
private val prefillRates = mapOf(1 to 25.0, 2 to 60.0, 3 to 80.0, 4 to 100.0)

fun main() {
    val normal = FakeHost(decodeRates, prefillRates)
    val tuned = AutoTuner(normal, topology, 4, 4, yielding = { false }, clock = { 0L }).run()
    check(tuned.state == TuningState.TUNED && tuned.decode == 3 && tuned.batch == 4 && tuned.stopReason == "complete") { "normal run: $tuned" }
    check(normal.benches.size == (2 + 2) * TuningPolicy.RUNS_PER_CANDIDATE && tuned.benches == normal.benches.size) { "2 decode + 2 batch candidates: ${normal.benches.size}" }
    check(normal.setCalls.last() == (3 to 4)) { "best values applied last" }
    check(tuned.evidence.count { it.phase == "decode" } == 2 && tuned.evidence.count { it.phase == "batch" } == 2)

    var benchCount = 0
    val yielded = FakeHost(decodeRates, prefillRates, onBench = { benchCount = it })
    val yieldAfter = AutoTuner(yielded, topology, 4, 4, yielding = { benchCount >= 5 }, clock = { 0L }).run()
    check(yieldAfter.state == TuningState.KEPT && yieldAfter.stopReason == "yielded") { "yield keeps values: $yieldAfter" }
    check(yielded.setCalls.last() == (4 to 4)) { "yield restores the current values" }

    val hot = FakeHost(decodeRates, prefillRates, onBench = { if (it >= 3) Unit })
    hot.reading = ThermalReading(3, Double.NaN, null)
    val thermal = AutoTuner(hot, topology, 4, 4, yielding = { false }, clock = { 0L }).run()
    check(thermal.state == TuningState.KEPT && thermal.stopReason == "thermal:status" && hot.benches.isEmpty()) { "thermal limit before any run: $thermal" }

    val warm = FakeHost(decodeRates, prefillRates)
    warm.warming = 40.0
    val ended = AutoTuner(warm, topology, 4, 4, yielding = { false }, clock = { 0L }).run()
    check(ended.state == TuningState.KEPT && ended.stopReason == "thermal:end" && warm.benches.size == 1) { "a run that ends at 80 degrees stops the sweep: $ended" }
    check(warm.setCalls.last() == (4 to 4)) { "a thermal stop restores the current values" }

    var now = 0L
    val slow = FakeHost(decodeRates, prefillRates, onBench = { now += TuningPolicy.BUDGET_MILLIS / 3 + 1 })
    val budget = AutoTuner(slow, topology, 4, 4, yielding = { false }, clock = { now }).run()
    // Run time is what the budget counts: a run just over a third of the budget reaches it after three runs, so the fourth never starts.
    check(slow.benches.size == 3 && budget.state == TuningState.KEPT && budget.stopReason == "decode:budget;batch:budget") { "run time over the budget stops the sweep: $budget benches=${slow.benches.size}" }

    val noisyHost = FakeHost(decodeRates, prefillRates, noisy = true)
    val noisy = AutoTuner(noisyHost, topology, 2, 2, yielding = { false }, clock = { 0L }).run()
    check(noisy.state == TuningState.KEPT && noisy.stopReason == "no accepted candidate" && noisyHost.setCalls.last() == (2 to 2)) { "noisy samples keep current values" }
    check(noisy.evidence.all { !it.accepted }) { "each noisy candidate is rejected" }

    // Budget ends after one complete decode candidate: that single sample must not select the phase (it used to pick decode 1).
    var sweepClock = 0L
    val partial = FakeHost(decodeRates, prefillRates, onBench = { sweepClock += TuningPolicy.BUDGET_MILLIS / 4 + 1 })
    val partialOutcome = AutoTuner(partial, topology, 4, 4, yielding = { false }, clock = { sweepClock }).run()
    check(partialOutcome.state == TuningState.KEPT && partialOutcome.decode == 4 && partialOutcome.batch == 4) { "one-candidate budget keeps current values: $partialOutcome" }
    check(partial.setCalls.last() == (4 to 4) && partialOutcome.stopReason.contains("budget")) { "partial sweep is recorded as budget: $partialOutcome" }
    check(partialOutcome.evidence.count { it.phase == "decode" } == 1) { "the measured candidate stays visible as evidence" }

    // A lower prompt count must beat the current one beyond the tie ratio; an exact tie keeps the current count.
    val tiedBatch = AutoTuner(FakeHost(decodeRates, mapOf(1 to 25.0, 2 to 100.0, 3 to 100.0, 4 to 100.0)), topology, 4, 4,
        yielding = { false }, clock = { 0L }).run()
    check(tiedBatch.state == TuningState.TUNED && tiedBatch.decode == 3 && tiedBatch.batch == 4) { "tied lower batch keeps current: $tiedBatch" }

    // The current decode count (8) is outside the candidates, so it is never measured and no advantage over it can be shown: keep it.
    val unmeasured = AutoTuner(FakeHost(decodeRates + (8 to 6.0), prefillRates), topology, 8, 4, yielding = { false }, clock = { 0L }).run()
    check(unmeasured.decode == 8 && unmeasured.batch == 4) { "unmeasured current count is kept: $unmeasured" }
    // One performance core: each phase has a single possible candidate, all measured, so the result is complete and cacheable.
    val single = CpuTopology(listOf(CpuCluster(null, listOf(0))), 1, true)
    val oneCore = AutoTuner(FakeHost(decodeRates, prefillRates), single, 1, 1, yielding = { false }, clock = { 0L }).run()
    check(oneCore.state == TuningState.TUNED && oneCore.decode == 1 && oneCore.batch == 1 && oneCore.stopReason == TuningCache.COMPLETE) { "single candidate per phase is complete: $oneCore" }
    // An unmeasured current value is not a measured winner: the same single-candidate sweep keeps it and is not stored.
    val unmeasuredCurrent = AutoTuner(FakeHost(decodeRates, prefillRates), single, 4, 4, yielding = { false }, clock = { 0L }).run()
    check(unmeasuredCurrent.state == TuningState.KEPT && unmeasuredCurrent.decode == 4 && unmeasuredCurrent.batch == 4) { "unmeasured current is kept, not stored: $unmeasuredCurrent" }
    // Unreadable sysfs (fallback topology): nothing is measured, the plan default stays, and the outcome is not stored.
    val blind = FakeHost(decodeRates, prefillRates)
    val unreadable = AutoTuner(blind, CpuTopologyClassifier.discover({ null }, 8), 4, 4, yielding = { false }, clock = { 0L }).run()
    check(unreadable.state == TuningState.KEPT && unreadable.stopReason == "topology-unreadable" && blind.benches.isEmpty() && blind.setCalls.isEmpty()) { "unreadable topology: $unreadable" }
    // The sweep starts from the default and goes down: the first measured candidate is the current decode count.
    val order = FakeHost(decodeRates, prefillRates)
    AutoTuner(order, topology, 4, 4, yielding = { false }, clock = { 0L }).run()
    check(order.benches.map { it.first }.distinct() == listOf(4, 3)) { "descending candidates: ${order.benches}" }
    // Memory pressure (MemAvailable fell > 300 MiB between polls): the sweep stops between runs, keeps the current values and
    // reports the memory-pressure reason. It is not an error, and the bench that was running is the last one counted.
    var pressed = false
    val pressure = FakeHost(decodeRates, prefillRates, onBench = { if (it >= 3) pressed = true }).also { it.pressed = { pressed } }
    val pressureOutcome = AutoTuner(pressure, topology, 4, 4, yielding = { false }, clock = { 0L }).run()
    check(pressureOutcome.state == TuningState.KEPT && pressureOutcome.stopReason == TuningGate.MEMORY_PRESSURE && pressure.benches.size == 3 &&
        pressure.decode == 4 && pressure.batch == 4) { "memory pressure stops the sweep: $pressureOutcome benches=${pressure.benches}" }
    println("AutoTunerChecks passed")
}
