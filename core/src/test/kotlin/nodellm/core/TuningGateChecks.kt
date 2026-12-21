package nodellm.core

/** The autotune sweep waits for quiet, yields to the master, admits a bench only when free RAM is ready, and stops on pressure. */
fun main() {
    val margin = TuningGate.MIN_AVAILABLE_BYTES
    val mib = 1L shl 20
    val quiet = TuningGate.STARTUP_QUIET_MILLIS
    val calm = TuningGate.GENERATION_QUIET_MILLIS
    val ready = 4_000L * mib
    check(TuningGate.blocker(quiet - 1, queued = false, masterActive = false, availableBytes = ready, memoryReady = true, thermalReady = true) == "startup")
    check(TuningGate.blocker(quiet, queued = true, masterActive = false, availableBytes = ready, memoryReady = true, thermalReady = true) == "queued-requests")
    check(TuningGate.blocker(quiet, queued = false, masterActive = true, availableBytes = ready, memoryReady = true, thermalReady = true) == "master-active")
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = -1, memoryReady = false, thermalReady = true) == TuningGate.LOW_MEMORY)
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = ready, memoryReady = true, thermalReady = true) == null)
    // Not steady above the requirement: the sweep waits, whatever the single reading is.
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = ready, memoryReady = false, thermalReady = true) == TuningGate.MEMORY_WAIT)
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = margin, memoryReady = false, thermalReady = true) == TuningGate.MEMORY_WAIT)
    check(!TuningGate.hasMargin(0) && TuningGate.hasMargin(margin))
    // Thermal wait: a hot phone holds the sweep (stop-free) while free RAM is not ready too; it ranks after the scheduling reasons.
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = ready, memoryReady = true, thermalReady = false) == TuningGate.THERMAL_WAIT)
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = ready, memoryReady = false, thermalReady = false) == TuningGate.THERMAL_WAIT)
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = ready, memoryReady = true, thermalReady = true) == null)
    check(TuningGate.blocker(quiet - 1, queued = false, masterActive = false, availableBytes = ready, memoryReady = true, thermalReady = false) == "startup")
    check(TuningGate.blocker(quiet, queued = true, masterActive = false, availableBytes = ready, memoryReady = true, thermalReady = false) == "queued-requests")
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = ready, memoryReady = true, thermalReady = false, warmingUp = true) == "warm-up")
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = ready, memoryReady = true, thermalReady = false, loading = true) == "model-loading")
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = -1, memoryReady = false, thermalReady = false) == TuningGate.LOW_MEMORY)
    // Scheduling: the warm-up runs outside the queue, so the sweep waits for it, after startup and before any queue decision.
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = ready, memoryReady = true, thermalReady = true, warmingUp = true) == "warm-up")
    check(TuningGate.blocker(quiet, queued = true, masterActive = true, availableBytes = ready, memoryReady = true, thermalReady = true, warmingUp = true) == "warm-up")
    check(TuningGate.blocker(quiet - 1, queued = false, masterActive = false, availableBytes = ready, memoryReady = true, thermalReady = true, warmingUp = true) == "startup")
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = ready, memoryReady = true, thermalReady = true, warmingUp = false) == null)
    // No context yet: the sweep waits for the first generation, it never creates the context itself.
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = ready, memoryReady = true, thermalReady = true, contextAllocated = false) == "no-context")
    // A generation that ended less than a minute ago holds the sweep; a null value means no generation has ended.
    check(TuningGate.blocker(quiet, false, false, ready, true, true, sinceGenerationMillis = calm - 1) == "after-generation")
    check(TuningGate.blocker(quiet, false, false, ready, true, true, sinceGenerationMillis = calm) == null)
    check(TuningGate.blocker(quiet, false, false, ready, true, true, sinceGenerationMillis = null) == null)
    // Pressure: a fall above 300 MiB between two polls; a smaller fall or an unknown reading does not count.
    check(TuningGate.pressureDrop(3_000 * mib, 2_699 * mib) && !TuningGate.pressureDrop(3_000 * mib, 2_700 * mib))
    check(!TuningGate.pressureDrop(-1, 0) && !TuningGate.pressureDrop(3_000 * mib, -1) && TuningGate.pressureDrop(3_000 * mib, 0))
    // A thrown low-memory guard keeps its own stop reason; any other failure is reported as a plain error.
    check(TuningGate.stopReason(IllegalStateException(TuningGate.LOW_MEMORY)) == TuningGate.LOW_MEMORY)
    check(TuningGate.stopReason(IllegalStateException(TuningGate.NO_ROOM_FOR_CONTEXT)) == TuningGate.NO_ROOM_FOR_CONTEXT)
    check(TuningGate.stopReason(IllegalStateException("No model is loaded")) == TuningGate.ERROR)
    check(TuningGate.stopReason(IllegalStateException()) == TuningGate.ERROR)
    // A result is stored only for the same model key it was started with.
    check(TuningGate.mayStore("k1", "k1") && !TuningGate.mayStore("k1", "k2") && !TuningGate.mayStore("k1", null))

    // The monitor counts only while a bench is armed; it trips on a fall above 300 MiB and stays tripped; unreadable polls are skipped.
    val samples = ArrayDeque<Long?>(listOf(3_000 * mib, null, 3_000 * mib - 200 * mib, 2_000 * mib, 1_000 * mib))
    val pressure = MemoryPressure { samples.removeFirst() }
    pressure.arm()
    check(!pressure.poll() && !pressure.poll())
    check(pressure.poll() && pressure.tripped && pressure.poll())
    check(!MemoryPressure { null }.also { it.arm() }.poll())
    // A model load in progress holds the sweep whatever the other conditions are; startup still comes first.
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = ready, memoryReady = true, thermalReady = true, loading = true) == "model-loading")
    check(TuningGate.blocker(quiet, queued = true, masterActive = true, availableBytes = ready, memoryReady = true, thermalReady = true, warmingUp = true, loading = true) == "model-loading")
    check(TuningGate.blocker(quiet - 1, queued = false, masterActive = false, availableBytes = ready, memoryReady = true, thermalReady = true, loading = true) == "startup")
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = ready, memoryReady = true, thermalReady = true, loading = false) == null)

    // The cool-down wait between candidates logs through the same throttle as the start wait: once on entry, then every 30 seconds.
    val coolLog = SweepWaitLog()
    check(coolLog.shouldLog(0, TuningGate.THERMAL_WAIT, periodic = true) && !coolLog.shouldLog(10_000, TuningGate.THERMAL_WAIT, periodic = true)) { "the first cool-down wait is logged, the next poll is not" }
    check(coolLog.shouldLog(30_000, TuningGate.THERMAL_WAIT, periodic = true)) { "a long cool-down wait is logged again every 30 seconds" }

    // Re-tune is a CPU measurement: refused on a GPU load (its timings would be stored under the CPU key) and with nothing loaded.
    check(TuningGate.retuneRefusal(true, InferenceDevice.CPU) == null) { "CPU load may re-tune" }
    check(TuningGate.retuneRefusal(true, InferenceDevice.GPU)!!.let { "GPU" in it && "CPU" in it }) { "GPU load is refused with a reason" }
    check(TuningGate.retuneRefusal(false, InferenceDevice.CPU)!!.startsWith("Load the model")) { "nothing loaded" }
    check(TuningGate.retuneRefusal(false, InferenceDevice.GPU)!!.startsWith("Load the model")) { "nothing loaded wins" }

    println("Tuning gate checks passed: startup, model-loading, queue, master, context, generation, memory readiness, pressure and low-memory blockers")
}
