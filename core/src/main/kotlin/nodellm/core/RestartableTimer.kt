package nodellm.core

import java.util.concurrent.Executor
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors

/**
 * A single-thread scheduler that can be started again after [close]: the executor is created by [start], so a service that is
 * stopped and recreated in the same process never submits work to a terminated pool. [close] is idempotent.
 */
class RestartableTimer(private val factory: ThreadFactory = Executors.defaultThreadFactory()) : AutoCloseable {
    private var timer: ScheduledExecutorService? = null

    /** Executor of the running timer, or null while stopped. */
    @get:Synchronized val executor: Executor? get() = timer

    /** Starts the periodic [task]; a call while already running keeps the existing schedule. Returns true when started. */
    @Synchronized fun start(periodSeconds: Long, task: Runnable): Boolean {
        if (timer != null) return false
        timer = Executors.newSingleThreadScheduledExecutor(factory).also { it.scheduleWithFixedDelay(task, 0, periodSeconds, TimeUnit.SECONDS) }
        return true
    }

    /** Runs [task] on the timer thread; ignored while stopped. */
    @Synchronized fun execute(task: Runnable) { timer?.execute(task) }

    @Synchronized override fun close() { timer?.shutdownNow(); timer = null }
}
