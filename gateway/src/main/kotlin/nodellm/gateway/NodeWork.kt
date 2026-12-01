package nodellm.gateway

/**
 * Requests CPU locks only while work is active and Wi-Fi locks while serving. The Android adapter applies these
 * decisions; effective background survival, LAN reachability and power use require separate target measurements.
 */
internal object NodeWork {
    data class Signals(val engineIdle: Boolean, val toolsBusy: Boolean, val downloadState: String?, val modelTask: String?, val serving: Boolean)
    data class Locks(val cpu: Boolean, val wifi: Boolean)
    val activeDownloads = setOf("DOWNLOADING", "VERIFYING", "PAUSING")
    val activeTasks = setOf("LOADING", "IMPORTING")

    fun locks(signals: Signals) = Locks(
        cpu = !signals.engineIdle || signals.toolsBusy || signals.downloadState in activeDownloads || signals.modelTask in activeTasks,
        wifi = signals.serving)
}

/** A platform lock (Android wake lock, Wi-Fi lock) as the controller sees it. */
internal interface WorkLock { val held: Boolean; fun acquire(); fun release() }

/**
 * Applies [NodeWork.Locks] and closes without races (reviews 18:30 and 18:35): apply and close share one monitor,
 * so an update already running finishes before close releases, and after close nothing can be acquired again. Every
 * platform lock is handled on its own: a failed acquire is retried on the next apply only for the locks still missing,
 * and a failed release never keeps another lock held. Failures are returned so the adapter can report them.
 */
internal class LockController(private val cpu: List<WorkLock>, private val wifi: List<WorkLock>) : AutoCloseable {
    private val monitor = Any()
    private var closed = false

    fun apply(locks: NodeWork.Locks): List<Throwable> = synchronized(monitor) {
        if (closed) return emptyList()
        val failures = mutableListOf<Throwable>()
        cpu.forEach { if (locks.cpu) attempt(failures) { it.acquire() } else release(it, failures) }   // renewed with a timeout on each apply
        wifi.forEach { if (locks.wifi) attempt(failures) { if (!it.held) it.acquire() } else release(it, failures) }
        failures
    }

    override fun close() = synchronized(monitor) {
        closed = true
        (cpu + wifi).forEach { release(it, mutableListOf()) }
    }

    private fun release(lock: WorkLock, failures: MutableList<Throwable>) = attempt(failures) { if (lock.held) lock.release() }
    private inline fun attempt(failures: MutableList<Throwable>, step: () -> Unit) { try { step() } catch (error: Exception) { failures += error } }
}
