package nodellm.core

private fun reading(status: Int = 0, headroom: Double = Double.NaN, cpu: Double? = null) = ThermalReading(status, headroom, cpu)

fun main() {
    val normal = reading(status = 2, headroom = 0.7, cpu = 43.0)
    check(TuningThermal.limitReason(normal, startCelsius = 43.0) == null) { "moderate status at rest keeps tuning" }
    check(TuningThermal.limitReason(reading(status = 3), null) == "status") { "SEVERE stops tuning" }
    check(TuningThermal.limitReason(reading(status = 4), null) == "status") { "CRITICAL stops tuning" }
    check(TuningThermal.limitReason(reading(headroom = 0.94), null) == null) { "headroom below the margin keeps tuning" }
    check(TuningThermal.limitReason(reading(headroom = 0.95), null) == "headroom") { "headroom at the margin stops tuning" }
    check(TuningThermal.limitReason(reading(headroom = Double.NaN), null) == null) { "unsupported headroom is ignored" }
    check(TuningThermal.limitReason(reading(cpu = 84.9), null) == null) { "below the absolute cap keeps tuning" }
    check(TuningThermal.limitReason(reading(cpu = 85.0), null) == "cap") { "absolute cap stops tuning" }
    check(TuningThermal.limitReason(reading(cpu = 60.0), startCelsius = 40.0) == null) { "20 degrees of rise is allowed" }
    check(TuningThermal.limitReason(reading(cpu = 66.0), startCelsius = 40.0) == "rise") { "more than 25 degrees of rise stops tuning" }
    check(TuningThermal.limitReason(reading(cpu = 66.0), startCelsius = null) == null) { "no baseline skips the rise guard" }
    check(TuningThermal.limitReason(reading(cpu = null), startCelsius = 40.0) == null) { "unreadable CPU sensor does not stop by itself" }
    check(TuningThermal.limitReason(reading(status = 3, cpu = null), null) == "status") { "status wins without a CPU sensor" }

    var samples = 0
    val poll = ThermalPoll(intervalMillis = 10_000)
    poll.read(0) { samples++; normal }
    poll.read(9_999) { samples++; reading(status = 3) }
    check(samples == 1) { "a reading is reused within the interval" }
    check(poll.read(9_999) { samples++; normal }.status == 2) { "the cached reading is returned, not the new sample" }
    val fresh = poll.read(10_000) { samples++; reading(status = 3) }
    check(samples == 2 && fresh.status == 3) { "a new sample is taken at the interval" }
    println("TuningThermalChecks passed")
}
