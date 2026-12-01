package nodellm.core

import java.util.concurrent.atomic.AtomicInteger

/**
 * Counts the calls of clients and the master that wait for, or hold, the inference monitor. A background warm-up polls
 * [waiting] between batches and yields, so a request never queues behind a prefill it did not ask for.
 */
class InferenceWaiters {
    private val count = AtomicInteger(0)

    val waiting: Boolean get() = count.get() > 0

    /** Runs [block] holding [lock]; the call is counted from before the lock is requested until [block] returns or fails. */
    fun <T> counted(lock: Any, block: () -> T): T {
        count.incrementAndGet()
        try {
            return synchronized(lock) { block() }
        } finally {
            count.decrementAndGet()
        }
    }
}
