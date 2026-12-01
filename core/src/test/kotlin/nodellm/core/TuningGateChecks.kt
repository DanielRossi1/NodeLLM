package nodellm.core

/** The autotune sweep waits for quiet, yields to the master, and never runs with too little free RAM. */
fun main() {
    val margin = TuningGate.MIN_AVAILABLE_BYTES
    val quiet = TuningGate.STARTUP_QUIET_MILLIS
    check(TuningGate.blocker(quiet - 1, queued = false, masterActive = false, availableBytes = margin * 4) == "startup")
    check(TuningGate.blocker(quiet, queued = true, masterActive = false, availableBytes = margin * 4) == "queued-requests")
    check(TuningGate.blocker(quiet, queued = false, masterActive = true, availableBytes = margin * 4) == "master-active")
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = margin - 1) == TuningGate.LOW_MEMORY)
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = -1) == TuningGate.LOW_MEMORY)
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = margin) == null)
    check(!TuningGate.hasMargin(0) && TuningGate.hasMargin(margin))
    // Scheduling: the warm-up runs outside the queue, so the sweep waits for it, after startup and before any queue decision.
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = margin * 4, warmingUp = true) == "warm-up")
    check(TuningGate.blocker(quiet, queued = true, masterActive = true, availableBytes = margin * 4, warmingUp = true) == "warm-up")
    check(TuningGate.blocker(quiet - 1, queued = false, masterActive = false, availableBytes = margin * 4, warmingUp = true) == "startup")
    check(TuningGate.blocker(quiet, queued = false, masterActive = false, availableBytes = margin * 4, warmingUp = false) == null)
    // A thrown low-memory guard keeps its own stop reason; any other failure is reported as a plain error.
    check(TuningGate.stopReason(IllegalStateException(TuningGate.LOW_MEMORY)) == TuningGate.LOW_MEMORY)
    check(TuningGate.stopReason(IllegalStateException("No model is loaded")) == TuningGate.ERROR)
    check(TuningGate.stopReason(IllegalStateException()) == TuningGate.ERROR)
    // A result is stored only for the same model key it was started with.
    check(TuningGate.mayStore("k1", "k1") && !TuningGate.mayStore("k1", "k2") && !TuningGate.mayStore("k1", null))

    println("Tuning gate checks passed: startup, queue, master and low-memory blockers")
}
