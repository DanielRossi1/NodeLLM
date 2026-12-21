package nodellm.gateway

import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Owns one native handle so that it is never freed under a call that uses it. Calls run through [use] holding the lock shared,
 * so several may run at once; replacing the handle ([replace]) and closing it take the lock exclusively and wait for them.
 * [close] first calls [interrupt] so an in-flight call ends early (its cancellation) and the wait stays short; a call that
 * starts after [close] began is refused. Closing is final and idempotent.
 */
class NativeHandleGuard(private val free: (Long) -> Unit, private val interrupt: (Long) -> Unit) {
    private val lock = ReentrantReadWriteLock()
    @Volatile private var closing = false
    private var handle = 0L
    private var closed = false

    val isClosed: Boolean get() = closing

    /** Runs [block] with the handle held shared. Throws when closed or when no handle was installed yet. */
    fun <R> use(block: (Long) -> R): R = lock.read {
        check(!closing) { CLOSED_MESSAGE }
        check(handle != 0L) { NOT_LOADED_MESSAGE }
        block(handle)
    }

    /** Installs [fresh] as the handle, frees the previous one and runs [installed] under the same exclusive lock. */
    fun replace(fresh: Long, installed: () -> Unit = {}) {
        lock.write {
            if (closed) { free(fresh); throw IllegalStateException(CLOSED_MESSAGE) }
            val previous = handle
            handle = fresh
            installed()
            if (previous != 0L) free(previous)
        }
    }

    /** Asks the in-flight call (if any) to stop. Does nothing when closed or empty. */
    fun interruptInFlight() = lock.read { if (!closed && handle != 0L) interrupt(handle) }

    /** Frees the handle after every call in flight has returned. Later calls to [use] and [replace] are refused. */
    fun close() {
        if (closing) return
        closing = true
        interruptInFlight()
        lock.write {
            if (closed) return
            closed = true
            val current = handle
            handle = 0L
            if (current != 0L) free(current)
        }
    }

    /** True while a thread waits for the exclusive lock; a check uses it to observe a close that is blocked by a call. */
    fun exclusiveWaiterQueued(): Boolean = lock.hasQueuedThreads()

    companion object {
        const val CLOSED_MESSAGE = "Speech runtime closed"
        const val NOT_LOADED_MESSAGE = "No speech model loaded"
    }
}
