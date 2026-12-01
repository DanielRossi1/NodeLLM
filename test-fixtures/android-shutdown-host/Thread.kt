package nodellm.android
import java.util.concurrent.atomic.AtomicInteger
/** Host-only stand-in for java.lang.Thread. Injects construction/start faults without exhausting actual resources. */
class Thread(block: () -> Unit, name: String) {
    init { if (failConstruction.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) throw IllegalStateException("synthetic create failure") }
    private val worker = java.lang.Thread(block, name)
    fun start() {
        if (failStart.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) throw IllegalStateException("synthetic start failure")
        worker.start()
    }
    companion object {
        val failConstruction = AtomicInteger(); val failStart = AtomicInteger()
        fun sleep(ms: Long) = java.lang.Thread.sleep(ms)
        fun setDefaultUncaughtExceptionHandler(handler: java.lang.Thread.UncaughtExceptionHandler) = java.lang.Thread.setDefaultUncaughtExceptionHandler(handler)
    }
}
