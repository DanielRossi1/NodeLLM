package nodellm.core

private const val MIB = 1L shl 20
private const val START_MILLIS = 60_000L
private const val POLL_MILLIS = 5_000L
private val hot = ThermalReading(status = 2, headroom = 0.96, cpuCelsius = 70.0)
private val cool = ThermalReading(status = 0, headroom = Double.NaN, cpuCelsius = 45.0)

/** One poll at [nowMillis] with the sweep started at time 0, free RAM steady at 4 GiB and no other holds. */
private fun SweepStartPoll.at(nowMillis: Long, thermal: ThermalReading, availableBytes: Long = 4_000 * MIB): StartPoll =
    poll(nowMillis, sinceStartMillis = nowMillis, queued = false, masterActive = false, availableBytes = availableBytes, warmingUp = false,
        contextAllocated = true, sinceGenerationMillis = null, loading = false, thermal = thermal)

/** A hot phone holds the sweep in thermal-wait and the sweep starts on the first poll after the reading cools. */
private fun checkWaitsThenStarts() {
    val sweep = SweepStartPoll()
    for (k in 0 until 12) {
        val poll = sweep.at(START_MILLIS + POLL_MILLIS * k, hot)
        check(poll.blocker == TuningGate.THERMAL_WAIT && poll.stop == null) { "hot poll $k holds the sweep without stopping it: $poll" }
    }
    val cooled = sweep.at(START_MILLIS + POLL_MILLIS * 12, cool)
    check(cooled.blocker == null && cooled.stop == null) { "the first cool poll lets the sweep start: $cooled" }
}

/** A thermal wait ends as KEPT with "thermal:<limit>" once it has lasted more than the cap; the poll before it still waits. */
private fun checkCapEndsWait() {
    val sweep = SweepStartPoll()
    var now = START_MILLIS
    var poll = sweep.at(now, hot)
    while (poll.stop == null && now < START_MILLIS + 10 * TuningThermal.WAIT_CAP_MILLIS) {
        check(poll.blocker == TuningGate.THERMAL_WAIT) { "every poll before the cap is a thermal wait: $poll" }
        now += POLL_MILLIS
        poll = sweep.at(now, hot)
    }
    check(poll.stop == "thermal:headroom" && poll.blocker == TuningGate.THERMAL_WAIT) { "the cap ends the wait with the limit: $poll" }
    val waited = now - START_MILLIS
    check(waited > TuningThermal.WAIT_CAP_MILLIS && waited - POLL_MILLIS <= TuningThermal.WAIT_CAP_MILLIS) { "the wait ends just past 30 minutes: $waited ms" }
}

/** A cool phone cannot be capped: a reading that cools inside the wait restarts nothing and the sweep runs. */
private fun checkCoolingStartsBeforeCap() {
    val sweep = SweepStartPoll()
    var now = START_MILLIS
    repeat(TuningThermal.WAIT_CAP_MILLIS.toInt() / 2 / POLL_MILLIS.toInt()) { sweep.at(now, hot).also { now += POLL_MILLIS } }
    val cooled = sweep.at(now, cool)
    check(cooled.stop == null && cooled.blocker == null) { "a cool phone before the cap starts the sweep: $cooled" }
}

/** Ordering: low memory and the scheduling reasons still come before the thermal wait, and a hot start is never a stop by itself. */
private fun checkOrdering() {
    val lowMemory = SweepStartPoll().at(START_MILLIS, hot, availableBytes = -1)
    check(lowMemory.blocker == TuningGate.LOW_MEMORY && lowMemory.stop == TuningGate.LOW_MEMORY) { "unknown memory stops before the thermal wait: $lowMemory" }
    val startup = SweepStartPoll().poll(nowMillis = 1_000, sinceStartMillis = 1_000, queued = false, masterActive = false, availableBytes = 4_000 * MIB,
        warmingUp = false, contextAllocated = true, sinceGenerationMillis = null, loading = false, thermal = hot)
    check(startup.blocker == "startup" && startup.stop == null) { "startup still comes first while the phone is hot: $startup" }
}

fun main() {
    checkWaitsThenStarts()
    checkCapEndsWait()
    checkCoolingStartsBeforeCap()
    checkOrdering()
    println("SweepStartPoll checks passed: hot phone waits and starts after cooling, 30-minute cap, ordering with low memory and startup")
}
