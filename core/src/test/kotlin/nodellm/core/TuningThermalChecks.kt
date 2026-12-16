package nodellm.core

/** Largest typical burst rise of one benchmark run on the phone (16 Dec 2026 device runs; the 34.2 °C run is an outlier). */
private const val OBSERVED_BURST_C = 31.8

private fun reading(status: Int = 0, headroom: Double = Double.NaN, cpu: Double? = null) = ThermalReading(status, headroom, cpu)

fun main() {
    val normal = reading(status = 2, headroom = 0.7, cpu = 43.0)
    check(TuningThermal.runLimitReason(normal) == null) { "moderate status at rest keeps tuning" }
    check(TuningThermal.runLimitReason(reading(status = 3)) == "status") { "SEVERE stops tuning" }
    check(TuningThermal.runLimitReason(reading(status = 4)) == "status") { "CRITICAL stops tuning" }
    check(TuningThermal.runLimitReason(reading(headroom = 0.94)) == null) { "headroom below the margin keeps tuning" }
    check(TuningThermal.runLimitReason(reading(headroom = 0.95)) == "headroom") { "headroom at the margin stops tuning" }
    check(TuningThermal.runLimitReason(reading(headroom = Double.NaN)) == null) { "unsupported headroom is ignored" }
    check(TuningThermal.limitReason(reading(cpu = 84.9)) == null) { "below the absolute cap the start check keeps tuning" }
    check(TuningThermal.runLimitReason(reading(cpu = 84.9)) == "end") { "a run ending above the end limit stops before the cap" }
    check(TuningThermal.runLimitReason(reading(cpu = 85.0)) == "cap") { "absolute cap stops tuning" }
    check(TuningThermal.runLimitReason(reading(cpu = 69.0)) == null) { "the observed 42.2 to 69 degree window is not a stop" }
    check(TuningThermal.runLimitReason(reading(cpu = 79.9)) == null) { "a CPU that ends below the end limit keeps tuning, whatever the rise" }
    check(TuningThermal.limitReason(reading(cpu = 80.0)) == null && TuningThermal.limitReason(reading(cpu = 84.9)) == null) { "the start check ignores the end limit" }
    check(TuningThermal.aboveStartLimit(48.0) == null && TuningThermal.aboveStartLimit(48.1) == 48.1) { "a CPU at 48 C may start; above 48 C it waits" }
    check(TuningThermal.aboveStartLimit(Double.NaN) == null && TuningThermal.aboveStartLimit(0.0) == null && TuningThermal.aboveStartLimit(null) == null) { "unreported readings never wait" }
    check(TuningThermal.COOL_WAIT_MILLIS == 3 * 60_000L && TuningThermal.START_LIMIT_C == 48.0 && TuningThermal.END_LIMIT_C == 80.0 && TuningThermal.CAP_C == 85.0) { "provisional limits: start 48, end 80, cap 85, cool-down 3 minutes" }
    // Invariant: a run that starts at the start limit and rises by the observed burst must end below the end limit.
    check(TuningThermal.START_LIMIT_C + OBSERVED_BURST_C < TuningThermal.END_LIMIT_C) { "start limit plus the observed burst stays below the end limit" }
    check(TuningThermal.runLimitReason(reading(cpu = 80.0)) == "end") { "a run that ends at the end limit stops" }
    check(TuningThermal.runLimitReason(reading(cpu = 81.0)) == "end") { "a run that ends at 81 degrees stops" }
    check(TuningThermal.runLimitReason(reading(cpu = 76.4)) == null) { "the 42.2 to 76.4 degree outlier from a cool start is not a stop" }
    // Regression: a 46 degree rise inside one run is not a stop; only the end level and the absolute limits are.
    check(TuningThermal.runLimitReason(reading(cpu = 66.0)) == null) { "a 46 degree rise that ends at 66 degrees keeps tuning" }
    check(TuningThermal.runLimitReason(reading(status = 3, cpu = null)) == "status") { "status wins without a CPU sensor" }

    var samples = 0
    val poll = ThermalPoll(intervalMillis = 10_000)
    poll.read(0) { samples++; normal }
    poll.read(9_999) { samples++; reading(status = 3) }
    check(samples == 1) { "a reading is reused within the interval" }
    check(poll.read(9_999) { samples++; normal }.status == 2) { "the cached reading is returned, not the new sample" }
    val fresh = poll.read(10_000) { samples++; reading(status = 3) }
    check(samples == 2 && fresh.status == 3) { "a new sample is taken at the interval" }
    // Regression: a run's end reading must be fresh even when the cache is younger than the interval (a short bench).
    poll.clear()
    check(poll.read(10_001) { samples++; normal }.status == 2 && samples == 3) { "clear() forces a fresh sample inside the interval" }
    // The rise is diagnostic (the logged riseC): an unreported CPU reading (NaN, 0 or out of range) is unavailable, never a rise.
    check(TuningThermal.rise(startCelsius = 0.0, endCelsius = 66.0) == null) { "a 0 C baseline is unset, not a rise" }
    check(TuningThermal.rise(startCelsius = Double.NaN, endCelsius = 66.0) == null) { "a NaN baseline is unset" }
    check(TuningThermal.rise(startCelsius = 40.0, endCelsius = Double.NaN) == null) { "a NaN end reading is unset" }
    check(TuningThermal.rise(startCelsius = 40.0, endCelsius = 0.0) == null) { "a 0 C end reading is unset" }
    check(TuningThermal.rise(startCelsius = null, endCelsius = 66.0) == null) { "a missing baseline gives no rise" }
    check(TuningThermal.rise(startCelsius = 40.0, endCelsius = 66.0) == 26.0) { "a usable pair gives the rise" }
    check(TuningThermal.runLimitReason(reading(cpu = 0.0)) == null) { "a 0 C end reading does not stop tuning" }
    check(TuningThermal.runLimitReason(reading(cpu = Double.NaN)) == null) { "a NaN end reading does not stop tuning" }
    check(TuningThermal.runLimitReason(reading(cpu = 151.0)) == null) { "an out-of-range reading is unavailable, not a cap" }
    // Start check: the same absolute limits as the tuner, with no rise (no run has started); a cool phone may start.
    check(TuningThermal.limitReason(normal) == null) { "a moderate phone at rest may start" }
    check(TuningThermal.limitReason(reading(status = 3)) == "status") { "a SEVERE phone waits before the sweep" }
    check(TuningThermal.limitReason(reading(headroom = 0.95)) == "headroom") { "headroom at the margin holds the start" }
    check(TuningThermal.limitReason(reading(cpu = 85.0)) == "cap") { "the absolute cap holds the start" }
    check(TuningThermal.limitReason(reading(cpu = 66.0)) == null) { "the start check judges absolute limits only" }
    check(TuningThermal.limitReason(reading(cpu = null)) == null && TuningThermal.WAIT_CAP_MILLIS == 30 * 60_000L) { "an unreadable sensor does not hold the start; the wait cap is 30 minutes" }
    // Wait budget: only intervals between two consecutive waiting polls count, and the cap is exceeded only while waiting.
    val budget = ThermalWaitBudget(capMillis = 10_000)
    check(!budget.observe(0, waiting = true) && !budget.observe(5_000, waiting = true)) { "5 s of wait is under the cap" }
    check(!budget.observe(10_000, waiting = false) && !budget.observe(15_000, waiting = true)) { "a cool interval and the first wait after it do not count" }
    check(!budget.observe(20_000, waiting = true)) { "the second wait interval makes 10 s, not more than the cap" }
    check(budget.observe(25_000, waiting = true) && !budget.observe(30_000, waiting = false)) { "more than the cap while waiting ends the wait" }
    println("TuningThermalChecks passed")
}
