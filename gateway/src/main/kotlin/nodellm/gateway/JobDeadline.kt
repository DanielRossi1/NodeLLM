package nodellm.gateway

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Monotonic time, including queueing. Cancellation is cooperative, never a forced runtime teardown. */
internal class JobDeadline(val timeoutMillis: Long, clock: () -> Long) {
    private val expires = clock() + timeoutMillis
    var exceeded = false
        private set
    fun remaining(clock: () -> Long) = (expires - clock()).coerceAtLeast(0)
    fun expire(clock: () -> Long): Boolean {
        if (exceeded || remaining(clock) > 0) return false
        exceeded = true
        return true
    }
    companion object {
        const val DEFAULT_MILLIS = 600_000L
        const val MAX_MILLIS = 600_000L
        const val ERROR = "Request deadline exceeded. Partial text is kept; the request will not be sent again."
        fun validate(value: Long) = require(value in 1..MAX_MILLIS) { "timeoutMillis must be an integer from 1 to 600000." }
    }
}

/** One timer for the engine, independent of clients polling or disconnecting. */
internal class JobDeadlineMonitor(expire: () -> Unit) : AutoCloseable {
    private val timer = Executors.newSingleThreadScheduledExecutor { action ->
        Thread(action, "nodellm-deadlines").apply { isDaemon = true }
    }
    init { timer.scheduleWithFixedDelay(expire, 100, 100, TimeUnit.MILLISECONDS) }
    override fun close() { timer.shutdownNow() }
}
