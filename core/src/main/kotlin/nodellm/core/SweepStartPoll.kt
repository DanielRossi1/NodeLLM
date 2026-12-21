package nodellm.core

/**
 * One poll of the sweep's start. [blocker] holds the sweep ([TuningGate] reason) or is null when it may run now; [stop] is the
 * stop reason that ends it instead of waiting. [memory] and [thermal] are the readings of this poll, for the status page.
 */
data class StartPoll(val blocker: String?, val stop: String?, val memory: SweepMemoryReadiness.Verdict, val thermal: ThermalReading)

/**
 * The sweep's start decision, polled by the platform every few seconds. Each poll feeds the free-RAM window, checks the
 * thermal reading with [TuningThermal.limitReason] (the same absolute limits the tuner applies), and ends a thermal wait
 * once it has lasted [TuningThermal.WAIT_CAP_MILLIS] in total; a free-memory wait ends the same way after
 * [SweepMemoryReadiness.WAIT_CAP_MILLIS] with [SweepMemoryReadiness.MEMORY_STOP_REASON]. [totalBytes] is MemTotal (negative when unknown). Pure: the caller supplies every reading and the clock.
 */
class SweepStartPoll {
    private val memory = SweepMemoryReadiness()
    private val thermalWait = ThermalWaitBudget()
    private val memoryWait = ThermalWaitBudget(SweepMemoryReadiness.WAIT_CAP_MILLIS)

    fun poll(nowMillis: Long, sinceStartMillis: Long, queued: Boolean, masterActive: Boolean, availableBytes: Long, totalBytes: Long, warmingUp: Boolean,
             contextAllocated: Boolean, sinceGenerationMillis: Long?, loading: Boolean, thermal: ThermalReading): StartPoll {
        if (loading) memory.clear()
        val verdict = memory.observe(nowMillis, availableBytes, SweepMemoryReadiness.BENCH_NEED_BYTES, totalBytes)
        val coolReason = TuningThermal.limitReason(thermal)
        val blocker = TuningGate.blocker(sinceStartMillis, queued, masterActive, availableBytes, verdict.ready, thermalReady = coolReason == null,
            warmingUp = warmingUp, contextAllocated = contextAllocated, sinceGenerationMillis = sinceGenerationMillis, loading = loading)
        val capped = thermalWait.observe(nowMillis, blocker == TuningGate.THERMAL_WAIT, held = blocker != null)
        val memoryCapped = memoryWait.observe(nowMillis, blocker == TuningGate.MEMORY_WAIT, held = blocker != null)
        val stop = when {
            blocker == TuningGate.LOW_MEMORY -> blocker
            memoryCapped -> SweepMemoryReadiness.MEMORY_STOP_REASON
            capped -> "thermal:$coolReason"
            else -> null
        }
        return StartPoll(blocker, stop, verdict, thermal)
    }
}
