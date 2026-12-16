package nodellm.gateway

import nodellm.core.*

/**
 * Synthetic device whose CPU temperature moves only where the test moves it: each run adds [benchHeat], each [setThreads] call
 * adds [betweenHeat], and each [coolDown] wait lowers it by [coolPerPause] (0 means it never cools).
 */
private class HeatingHost(start: Double, private val benchHeat: Double, private val betweenHeat: Double = 0.0,
                          private val coolPerPause: Double = 0.0, private val onPause: (Long) -> Unit = {},
                          private val decodeSpeed: Map<Int, Double> = emptyMap()) : TuningHost {
    var celsius = start
    var benches = 0
    var pauses = 0
    private var decodeThreads = 0
    override fun setThreads(decode: Int, batch: Int) { celsius += betweenHeat; decodeThreads = decode }
    override fun bench(promptTokens: Int, decodeTokens: Int): DoubleArray {
        benches++
        celsius += benchHeat
        // Real timings never repeat exactly; identical samples would be rejected by the sanity check.
        val jitter = 1.0 + 0.002 * (benches % 3)
        val decodeMs = decodeTokens / 8.0 * 1000 * jitter / (decodeSpeed[decodeThreads] ?: 1.0)
        return doubleArrayOf(promptTokens / 100.0 * 1000 * jitter, promptTokens.toDouble(), decodeMs, decodeTokens.toDouble())
    }
    override fun thermal() = ThermalReading(0, Double.NaN, celsius)
    override fun coolDown(cpuCelsius: Double, limitCelsius: Double, millis: Long) {
        check(millis == TuningThermal.POLL_MILLIS && cpuCelsius > limitCelsius && limitCelsius == TuningThermal.START_LIMIT_C) { "wait at the poll cadence" }
        pauses++
        onPause(millis)
        celsius -= coolPerPause
    }
}

/**
 * A burst device: every run ends at [baseline] + [burst] degrees, as a single-sensor burst does on the phone, and a cool-down
 * returns it to [baseline]. Models the observed 42 → 69 °C window that repeats on every run.
 */
private class BurstHost(private val baseline: Double, private val burst: Double) : TuningHost {
    private var celsius = baseline
    var benches = 0
    var coolWaits = 0
    override fun setThreads(decode: Int, batch: Int) {}
    override fun bench(promptTokens: Int, decodeTokens: Int): DoubleArray {
        benches++
        celsius = baseline + burst
        val jitter = 1.0 + 0.002 * (benches % 3)
        return doubleArrayOf(promptTokens / 100.0 * 1000 * jitter, promptTokens.toDouble(), decodeTokens / 8.0 * 1000 * jitter, decodeTokens.toDouble())
    }
    override fun thermal() = ThermalReading(0, Double.NaN, celsius)
    override fun coolDown(cpuCelsius: Double, limitCelsius: Double, millis: Long) { coolWaits++; celsius = baseline }
}

/** Benches add no heat; the CPU reads [baseline] before each run and [end] after it (null: the sensor reports nothing). */
private class BaselineHost(private val baseline: Double?, private val end: Double?) : TuningHost {
    var benches = 0
    override fun setThreads(decode: Int, batch: Int) {}
    override fun bench(promptTokens: Int, decodeTokens: Int): DoubleArray {
        benches++
        val jitter = 1.0 + 0.002 * (benches % 3)
        return doubleArrayOf(promptTokens / 100.0 * 1000 * jitter, promptTokens.toDouble(), decodeTokens / 8.0 * 1000 * jitter, decodeTokens.toDouble())
    }
    override fun thermal() = ThermalReading(0, Double.NaN, end)
    override fun thermalFresh() = ThermalReading(0, Double.NaN, baseline)
    override fun coolDown(cpuCelsius: Double, limitCelsius: Double, millis: Long) = error("an unset or cool baseline never waits")
}

/** Cool before the first run; the reading after any run is [afterRun] (status, headroom and CPU as the platform reports them). */
private class AfterRunHost(private val afterRun: ThermalReading) : TuningHost {
    var benches = 0
    override fun setThreads(decode: Int, batch: Int) {}
    override fun bench(promptTokens: Int, decodeTokens: Int): DoubleArray {
        benches++
        val jitter = 1.0 + 0.002 * (benches % 3)
        return doubleArrayOf(promptTokens / 100.0 * 1000 * jitter, promptTokens.toDouble(), decodeTokens / 8.0 * 1000 * jitter, decodeTokens.toDouble())
    }
    override fun thermal() = if (benches == 0) ThermalReading(0, Double.NaN, 40.0) else afterRun
    override fun coolDown(cpuCelsius: Double, limitCelsius: Double, millis: Long) = error("the cool first run never waits")
}

private val fourCores = CpuTopology(listOf(CpuCluster(null, listOf(0, 1, 2, 3))), 4, true)
/** One core: each phase has a single candidate, so a complete sweep is 2 phases x (warm-up + measured) runs. */
private val oneCore = CpuTopology(listOf(CpuCluster(null, listOf(0))), 1, true)
private const val ONE_CORE_BENCHES = 2 * (TuningPolicy.WARMUP_RUNS + TuningPolicy.MEASURED_RUNS)
private const val COOL_POLLS = (TuningThermal.COOL_WAIT_MILLIS / TuningThermal.POLL_MILLIS).toInt()

private fun tune(host: TuningHost, topology: CpuTopology = oneCore, decode: Int = 1, batch: Int = 1) =
    AutoTuner(host, topology, decode, batch, yielding = { false }, clock = { 0L }).run()

fun main() {
    // Regression: the observed 42.2 → 69.0 °C window (rise 26.8, one ~16 s run on an idle phone) is not a stop. The sweep cools
    // before every run, so each burst starts from 42.2 °C and the sweep completes with the same ends.
    val burst = BurstHost(baseline = 42.2, burst = 26.8)
    val window = tune(burst)
    check(window.state == TuningState.TUNED && window.stopReason == TuningCache.COMPLETE && burst.benches == ONE_CORE_BENCHES) {
        "a 42 to 69 degree window completes: $window benches=${burst.benches}"
    }
    check(burst.coolWaits == ONE_CORE_BENCHES - 1) { "every run after the first waits for the 69 degree CPU to cool: ${burst.coolWaits}" }

    // A 30 degree rise that ends at 74 °C is below the end limit, so it completes as well.
    val rise30 = tune(BurstHost(baseline = 44.0, burst = 30.0))
    check(rise30.state == TuningState.TUNED && rise30.stopReason == TuningCache.COMPLETE) { "a 30 degree rise to 74 completes: $rise30" }

    // A run that ends at 80 °C reaches the end limit and stops with the current threads kept.
    val endStop = HeatingHost(start = 42.0, benchHeat = 38.0)
    val end = tune(endStop, fourCores, decode = 4, batch = 4)
    check(end.state == TuningState.KEPT && end.stopReason == "thermal:end" && endStop.benches == 1) { "a run ending at 80 degrees stops: $end benches=${endStop.benches}" }
    check(end.decode == 4 && end.batch == 4 && end.evidence.isEmpty()) { "an end-limit stop keeps the current threads and stores no evidence: $end" }

    // Regression: a 46 degree rise inside one run (20 → 66 °C) is not a stop: the end level is what limits a run, and the CPU cools.
    val glitch = BurstHost(baseline = 20.0, burst = 46.0)
    val glitchFree = tune(glitch)
    check(glitchFree.state == TuningState.TUNED && glitchFree.stopReason == TuningCache.COMPLETE && glitch.benches == ONE_CORE_BENCHES) {
        "a 46 degree rise ending at 66 degrees completes: $glitchFree benches=${glitch.benches}"
    }

    // Absolute limits are checked after each run too: a run that ended under throttling is not scored and stops the sweep.
    val throttled = listOf(
        "thermal:status" to ThermalReading(3, Double.NaN, 50.0),
        "thermal:headroom" to ThermalReading(0, 0.95, 50.0),
        "thermal:cap" to ThermalReading(0, Double.NaN, 85.0),
    )
    for ((reason, after) in throttled) {
        val host = AfterRunHost(after)
        val stopped = tune(host, fourCores, decode = 4, batch = 4)
        check(stopped.state == TuningState.KEPT && stopped.stopReason == reason && host.benches == 1 && stopped.evidence.isEmpty()) {
            "a run that ends with $reason is not scored and stops the sweep: $stopped benches=${host.benches}"
        }
        check(stopped.decode == 4 && stopped.batch == 4) { "a $reason stop after a run keeps the current threads: $stopped" }
    }

    // The absolute cap still refuses a sweep that starts hot: no run is measured.
    val hotStart = HeatingHost(start = 86.0, benchHeat = 0.0)
    val refused = tune(hotStart, fourCores, decode = 4, batch = 4)
    check(refused.stopReason == "thermal:cap" && hotStart.benches == 0) { "a hot start is refused before any run: $refused" }

    // A hot CPU at the start of a run (53 °C, above the 48 °C start limit) waits for cooling, then the sweep runs and completes.
    val cooling = HeatingHost(start = 53.0, benchHeat = 0.0, coolPerPause = 2.5)
    val cooled = tune(cooling)
    check(cooled.state == TuningState.TUNED && cooled.stopReason == TuningCache.COMPLETE && cooling.pauses == 2) {
        "a 53 degree CPU waits two polls to reach 48 and then completes: $cooled pauses=${cooling.pauses}"
    }

    // Each of the four candidates reheats the CPU by 27.5 degrees and waits 11 polls (110 s, under the 3-minute cap) to cool to
    // 48 °C. Three threads decode 10 % faster, so the decode sanity rule passes and the sweep reaches the prompt phase. The waits
    // total 440 s, above the 400 s budget, yet the budget counts run time only: no bench runs long, so no candidate is cut short.
    var waited = 0L
    val longCool = HeatingHost(start = 48.0, benchHeat = 0.0, betweenHeat = 27.5, coolPerPause = 2.5, onPause = { waited += it },
        decodeSpeed = mapOf(3 to 1.0, 4 to 0.9))
    val longWait = AutoTuner(longCool, fourCores, 4, 4, yielding = { false }, clock = { 0L }).run()
    check(longCool.pauses == 4 * 11 && waited == 440_000L && waited > TuningPolicy.BUDGET_MILLIS) { "four waits of 110 s total 440 s: pauses=${longCool.pauses} waited=$waited" }
    check(longCool.benches == TuningPolicy.MAXIMUM_BENCHES && !longWait.stopReason.contains("budget")) {
        "cool-down waits over the budget do not stop the sweep: $longWait benches=${longCool.benches}"
    }

    // A CPU that never cools is waited on for at most 3 minutes per candidate; the sweep ends KEPT with the current threads.
    val stuck = HeatingHost(start = 65.0, benchHeat = 0.0)
    val timedOut = tune(stuck, fourCores, decode = 4, batch = 4)
    check(timedOut.state == TuningState.KEPT && timedOut.stopReason == "thermal:cooldown-timeout") { "a CPU that never cools ends the sweep: $timedOut" }
    check(stuck.pauses == COOL_POLLS && stuck.benches == 0 && timedOut.decode == 4 && timedOut.batch == 4) {
        "the cool-down waits exactly the cap and then runs nothing: pauses=${stuck.pauses} benches=${stuck.benches}"
    }

    // Regression: an unreported baseline (0 C, NaN or missing) never waits or stops tuning, whatever the end reading is.
    for (unset in listOf(0.0, Double.NaN, null)) {
        val host = BaselineHost(baseline = unset, end = 70.0)
        val result = tune(host)
        check(result.state == TuningState.TUNED && result.stopReason == TuningCache.COMPLETE && host.benches == ONE_CORE_BENCHES) {
            "an unreported baseline ($unset) does not stop tuning: $result benches=${host.benches}"
        }
    }
    // Regression: an unreported end reading (NaN or 0) never ends a run, and a missing one never waits.
    for (unset in listOf(0.0, Double.NaN)) {
        val host = BaselineHost(baseline = 40.0, end = unset)
        val result = tune(host)
        check(result.state == TuningState.TUNED && host.benches == ONE_CORE_BENCHES) { "an unreported end ($unset) does not stop tuning: $result" }
    }

    println("AutoTuner thermal checks passed: a 42-69 burst window completes with cool-downs, end limit 80 stops, a 46 degree rise does not, absolute limits after a run stop unscored, a hot CPU waits and times out after 3 minutes, unset readings never stop or wait")
}
