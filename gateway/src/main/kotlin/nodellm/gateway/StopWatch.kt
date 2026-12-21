package nodellm.gateway

/**
 * While an engine call runs, repeats [interrupt] every [periodMillis] once [stopRequested] turns true. A job's cancel can arrive in the window
 * between the job's last stop check and the moment the native engine takes its own cancellation ticket (or clears its flag at the start of a
 * call); that single interrupt is then lost and the call would run to its end. The repeat closes the window without any engine-specific protocol.
 * [close] ends the watcher; it never outlives the call.
 */
class StopWatch(private val stopRequested: () -> Boolean, private val interrupt: () -> Unit, periodMillis: Long = PERIOD_MILLIS) : AutoCloseable {
    @Volatile private var closed = false
    private val thread = Thread({
        while (!closed) {
            if (!closed && stopRequested()) runCatching(interrupt)
            try { Thread.sleep(periodMillis) } catch (_: InterruptedException) { return@Thread }
        }
    }, "nodellm-stop-watch").apply { isDaemon = true; start() }

    override fun close() {
        closed = true; thread.interrupt()
        // Waits for a repeat that is already running: a late interrupt must never reach the next call of the same engine (which resets its own flag when it starts).
        if (Thread.currentThread() !== thread) try { thread.join(JOIN_MILLIS) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
    }

    companion object { const val PERIOD_MILLIS = 25L; private const val JOIN_MILLIS = 1_000L }
}
