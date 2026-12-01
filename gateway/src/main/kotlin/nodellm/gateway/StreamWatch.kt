package nodellm.gateway

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * One shared daemon timer for all open completion streams. The server does not report a client that disconnected
 * mid-write, so the stream watches for reads that stopped. The timer only detects: cancelling a stream runs on a small
 * daemon pool through [async], so one slow cancel cannot delay the idle checks of other streams.
 */
internal object StreamWatch {
    private val timer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "nodellm-stream-watch").apply { isDaemon = true }
    }
    private val closers: ExecutorService = Executors.newFixedThreadPool(4) { task ->
        Thread(task, "nodellm-stream-close").apply { isDaemon = true }
    }

    fun every(periodMillis: Long, check: () -> Unit): ScheduledFuture<*> =
        timer.scheduleAtFixedRate({ runCatching(check) }, periodMillis, periodMillis, TimeUnit.MILLISECONDS)

    /** Runs [task] off the timer thread; a failure is ignored, as the timer ignores failed checks. */
    fun async(task: () -> Unit) {
        closers.execute { runCatching(task) }
    }
}
