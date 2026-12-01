package nodellm.android

import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException

/** A closing page cannot admit queued work; shutdown races are a rejected admission, never a UI-thread exception. */
internal class ChannelWork(private val executor: ExecutorService) : AutoCloseable {
    @Volatile private var closed = false
    fun submit(active: () -> Boolean, rejected: () -> Unit = {}, discarded: () -> Unit = {}, body: () -> Unit): Boolean {
        if (closed || !active()) return false
        return try {
            executor.execute { if (!closed && active()) body() else discarded() }
            true
        } catch (_: RejectedExecutionException) {
            rejected()
            false
        }
    }
    override fun close() { closed = true; executor.shutdownNow() }
}
