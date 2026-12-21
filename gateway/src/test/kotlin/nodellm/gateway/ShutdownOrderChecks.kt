package nodellm.gateway

/** "Stop node" runs its phases in the documented order and one failing phase never skips the rest. */
fun main() {
    val order = ShutdownPhase.entries
    fun before(first: ShutdownPhase, second: ShutdownPhase) = check(order.indexOf(first) < order.indexOf(second)) { "$first must run before $second" }
    // Nothing new is admitted while work is wound down; work ends before the model goes; audio after the model; usage last.
    before(ShutdownPhase.STOP_SERVER, ShutdownPhase.CANCEL_WORK)
    before(ShutdownPhase.STOP_SERVER, ShutdownPhase.UNLOAD_MODEL)
    before(ShutdownPhase.CANCEL_WORK, ShutdownPhase.UNLOAD_MODEL)
    before(ShutdownPhase.UNLOAD_MODEL, ShutdownPhase.RELEASE_AUDIO)
    before(ShutdownPhase.UNLOAD_MODEL, ShutdownPhase.FLUSH_USAGE)
    check(order.last() == ShutdownPhase.FLUSH_USAGE)

    val ran = mutableListOf<ShutdownPhase>()
    ShutdownOrder.run({ ran += it }, { phase, error -> error("unexpected failure in $phase: $error") })
    check(ran == order) { "phases ran as $ran" }

    // A phase that throws is reported and the next ones still run.
    val seen = mutableListOf<ShutdownPhase>(); val failures = mutableListOf<ShutdownPhase>()
    ShutdownOrder.run({ phase -> seen += phase; if (phase == ShutdownPhase.STOP_SERVER || phase == ShutdownPhase.UNLOAD_MODEL) throw IllegalStateException("stuck") },
        { phase, _ -> failures += phase })
    check(seen == order && failures == listOf(ShutdownPhase.STOP_SERVER, ShutdownPhase.UNLOAD_MODEL)) { "seen $seen failures $failures" }

    // A VM failure is not swallowed.
    check(runCatching { ShutdownOrder.run({ throw OutOfMemoryError("heap") }, { _, _ -> }) }.exceptionOrNull() is OutOfMemoryError)
    println("Shutdown order checks passed: server first, work before model, audio after model, usage last, failures isolated")
}
