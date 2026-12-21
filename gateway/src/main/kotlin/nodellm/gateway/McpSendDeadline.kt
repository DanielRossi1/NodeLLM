package nodellm.gateway

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * An overall deadline for sending one request. Socket and HttpURLConnection read timeouts do not apply to writes, so a peer that
 * stops reading lets the send buffer fill and the write block for good. [guard] arms one entry on the shared timer
 * ([StreamWatch]), cancelled when the send ends; if it fires, [abort] closes the connection from another thread, which releases the
 * blocked write, and the caller gets an [McpSendTimeout] in place of the closed-socket error. No thread is created per request.
 */
internal object McpSendDeadline {
    private const val RUNNING = 0
    private const val DONE = 1
    private const val FIRED = 2

    /** Arms [task] to run after the delay and returns the call that cancels it; the shared timer, unless a check supplies its own. */
    internal val sharedTimer: (Long, () -> Unit) -> (() -> Unit) = { delay, task -> StreamWatch.after(delay, task).let { future -> { future.cancel(false); Unit } } }

    fun <T> guard(timeoutMillis: Long, abort: () -> Unit, arm: (Long, () -> Unit) -> (() -> Unit) = sharedTimer, send: () -> T): T {
        // One state decides the race between the send ending and the timer firing: whichever moves it out of RUNNING first wins.
        // A timer that fires just after the send completed finds DONE and does nothing, so a request that was sent is never
        // reported as a timeout (which would invite a retry of a call that may not be idempotent).
        val state = AtomicInteger(RUNNING)
        val cancelTimer = arm(timeoutMillis) {
            if (state.compareAndSet(RUNNING, FIRED)) StreamWatch.async(abort) // closing can wait on a lock, so never on the timer thread
        }
        try {
            val result = send()
            // HttpURLConnection writes through a PrintStream that swallows the error of an aborted write, so a send that
            // returns after the abort fired has still failed: the connection is closed.
            if (!state.compareAndSet(RUNNING, DONE)) throw McpSendTimeout(message(timeoutMillis))
            return result
        } catch (failure: McpSendTimeout) {
            throw failure
        } catch (failure: Exception) {
            if (!state.compareAndSet(RUNNING, DONE)) throw McpSendTimeout(message(timeoutMillis)).apply { initCause(failure) }
            throw failure
        } finally {
            cancelTimer()
        }
    }

    private fun message(timeoutMillis: Long) = "The server did not accept the request within $timeoutMillis ms"
}

/** The request could not be sent within its deadline because the server stopped reading. */
internal class McpSendTimeout(message: String) : IOException(message)
