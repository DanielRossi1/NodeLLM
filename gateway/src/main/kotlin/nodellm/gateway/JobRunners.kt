package nodellm.gateway

import nodellm.core.Job
import nodellm.core.ParallelSlots

/** Controls need the whole runtime (exclusive); the slot count follows the loaded runtime whenever nothing runs. */
internal fun JobEngine.nextJob(): Job? {
    if (scheduler.runningCount() == 0) scheduler.clientSlots = (backend?.parallelSlots ?: 1).coerceIn(1, ParallelSlots.MAXIMUM)
    return scheduler.next({ !parked(it) }, { it.id in controls })
}

/**
 * Request threads of parallel lanes (docs/continuous-batching.md): with more than one client slot every running
 * generation runs on its own thread, so the inference worker keeps admitting jobs while lanes decode together.
 */
internal class JobRunners {
    private val threads = mutableSetOf<Thread>()
    private var counter = 0

    fun start(body: () -> Unit) {
        val thread = synchronized(threads) {
            Thread({ try { body() } finally { synchronized(threads) { threads -= Thread.currentThread() } } },
                "nodellm-inference-lane-${++counter}").apply { isDaemon = true; threads += this }
        }
        thread.start()
    }

    /** Waits up to [millis] for each running lane thread; true when none is left alive. */
    fun joinAll(millis: Long): Boolean {
        val pending = synchronized(threads) { threads.toList() }
        pending.forEach { it.join(millis) }
        return pending.none { it.isAlive }
    }
}
