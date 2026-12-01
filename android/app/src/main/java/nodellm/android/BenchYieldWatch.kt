package nodellm.android

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs one native measurement while a watcher polls [yielding]. Queued work (a request or the master) sets the native yield
 * flag, so the measurement stops within one token instead of holding the backend lock for the whole run.
 */
internal class BenchYieldWatch(private val yielding: () -> Boolean, private val pollMillis: Long = POLL_MILLIS) {
    /** Returns null when the measurement was stopped by a yield request. */
    fun <T> during(measure: () -> T?): T? {
        val stop = AtomicBoolean(false)
        NativeTuningJni.nativeRequestBenchYield(false)
        val watcher = Thread({
            try {
                while (!stop.get()) {
                    if (yielding()) NativeTuningJni.nativeRequestBenchYield(true)
                    Thread.sleep(pollMillis)
                }
            } catch (_: InterruptedException) { }
        }, "nodellm-bench-watch").apply { isDaemon = true; start() }
        try {
            return measure()
        } finally {
            stop.set(true)
            watcher.join()
            NativeTuningJni.nativeRequestBenchYield(false)
        }
    }

    private companion object { const val POLL_MILLIS = 20L }
}
