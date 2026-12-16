package nodellm.gateway

import nodellm.core.*

/** Every bench takes [millis] of the fake clock, so the sweep's measured time is exactly the bench count times [millis]. */
private class TimedHost(private val millis: Long, private val onBench: (Long) -> Unit) : TuningHost {
    private var decode = 0
    private var batch = 0
    var benches = 0
    override fun setThreads(decode: Int, batch: Int) { this.decode = decode; this.batch = batch }
    override fun bench(promptTokens: Int, decodeTokens: Int): DoubleArray {
        benches++
        onBench(millis)
        // Decode 3 and prompt 4 are the fastest candidates, so the planned sweep has a real winner in both phases.
        val jitter = 1.0 + 0.002 * (benches % 3)
        val promptMs = promptTokens / (if (batch == 4) 100.0 else 60.0) * 1000 * jitter
        val decodeMs = decodeTokens / (if (decode == 3) 8.0 else 7.0) * 1000 * jitter
        return doubleArrayOf(promptMs, promptTokens.toDouble(), decodeMs, decodeTokens.toDouble())
    }
    override fun thermal() = ThermalReading(0, Double.NaN, null)
    override fun coolDown(cpuCelsius: Double, limitCelsius: Double, millis: Long) = error("the timed fixture never runs hot")
}

private val budgetTopology = CpuTopology(listOf(CpuCluster(null, listOf(0, 1, 2, 3))), 4, true)

fun main() {
    // Derivation: 16 benches x 20 s x 125 % = 400 s. The planned sweep (320 s) is inside six minutes of bench time.
    check(TuningPolicy.MAXIMUM_BENCHES == 16 && TuningPolicy.BENCH_MILLIS == 20_000L && TuningPolicy.BUDGET_MILLIS == 400_000L) { "derivation" }
    check(TuningRunner.MAXIMUM_CANDIDATES == 4) { "two decode and two prompt candidates" }
    check(TuningRunner.TIMEOUT_MILLIS == TuningPolicy.BUDGET_MILLIS + TuningRunner.MAXIMUM_CANDIDATES * TuningThermal.COOL_WAIT_MILLIS + 60_000L) {
        "control timeout = budget + candidates x cool-down cap + margin: ${TuningRunner.TIMEOUT_MILLIS}"
    }

    // A full sweep with every bench at the planned 20 s completes in the budget: all 16 benches run, no budget stop.
    var clockAt20 = 0L
    val planned = TimedHost(TuningPolicy.BENCH_MILLIS) { clockAt20 += it }
    val plannedOutcome = AutoTuner(planned, budgetTopology, 4, 4, yielding = { false }, clock = { clockAt20 }).run()
    check(planned.benches == TuningPolicy.MAXIMUM_BENCHES && plannedOutcome.benches == 16 && plannedOutcome.runMillis == 320_000L) {
        "planned sweep: benches=${planned.benches} outcome=$plannedOutcome"
    }
    check(plannedOutcome.stopReason == TuningCache.COMPLETE && plannedOutcome.state == TuningState.TUNED) { "planned sweep completes: $plannedOutcome" }

    // A bench 25 % slower than planned (25 s) still fits: the sixteenth run starts at 375 s, under the 400 s budget.
    var clockAt25 = 0L
    val slower = TimedHost(TuningPolicy.BENCH_MILLIS * 5 / 4) { clockAt25 += it }
    val slowerOutcome = AutoTuner(slower, budgetTopology, 4, 4, yielding = { false }, clock = { clockAt25 }).run()
    check(slower.benches == TuningPolicy.MAXIMUM_BENCHES && slowerOutcome.stopReason == TuningCache.COMPLETE) { "25 % slower benches still fit: $slowerOutcome" }

    println("TuningBudget checks passed: 16 benches x 20 s x 125 % = 400 s budget, control timeout covers four cool-down waits")
}
