package nodellm.core

import java.util.concurrent.TimeUnit

/**
 * Counts the generation lanes that run without the backend monitor so that releasing the native engine waits for them.
 * [drain] first asks the lanes to stop ([draining] is polled by their cancel callback), waits a bounded time for the last
 * one to leave, and only then runs the release; a lane that cannot stop in time makes the release fail instead of
 * freeing memory a lane still uses.
 */
class LaneGate {
    private val monitor = Object()
    private var inFlight = 0
    private var depth = 0
    @Volatile var draining: Boolean = false
        private set

    /** Runs [body] as one lane; refused while the engine is being released. */
    fun <T> enter(body: () -> T): T {
        synchronized(monitor) {
            if (draining) throw GenerationPreempted("The model is being unloaded.")
            inFlight++
        }
        try { return body() } finally { synchronized(monitor) { inFlight--; monitor.notifyAll() } }
    }

    val lanes: Int get() = synchronized(monitor) { inFlight }

    /** Waits for the running lanes (at most [timeoutMillis]) and runs [release] while no lane can start. Re-entrant. */
    fun <T> drain(timeoutMillis: Long, release: () -> T): T {
        synchronized(monitor) {
            depth++; draining = true
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
            while (inFlight > 0) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) { reopen(); throw IllegalStateException("A running request did not stop in time; the model was not released.") }
                TimeUnit.NANOSECONDS.timedWait(monitor, remaining)
            }
        }
        try { return release() } finally { synchronized(monitor) { reopen() } }
    }

    private fun reopen() { if (--depth == 0) draining = false }
}
