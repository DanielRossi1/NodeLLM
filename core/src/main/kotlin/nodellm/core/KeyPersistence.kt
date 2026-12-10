package nodellm.core

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** A registry image: [version] grows with every change, so an older image never overwrites a newer one. */
class KeySnapshot(val version: Long, val records: List<KeyRecord>)

/**
 * Writes the key registry. [now] is synchronous and throws (issue, revoke, configure, suspend, forget: durability is
 * security). [later] coalesces usage-counter writes into one asynchronous write after [delayMillis], taken from a fresh
 * snapshot and performed outside the registry monitor. Crash safety: a crash loses at most the usage counters of the
 * last coalescing window; keys, digests and revocations are always written before the call returns. [flush] writes
 * any pending image at once (shutdown).
 */
class KeyPersistence(private val sink: (List<KeyRecord>) -> Unit, private val delayMillis: Long = DEFAULT_DELAY_MILLIS) {
    private val writeLock = Any()
    private var written = Long.MIN_VALUE
    private val dirty = AtomicBoolean()
    private val executor: ScheduledExecutorService by lazy {
        Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "key-registry-writer").apply { isDaemon = true } }
    }

    fun now(snapshot: KeySnapshot) = synchronized(writeLock) { sink(snapshot.records); written = maxOf(written, snapshot.version) }

    fun later(snapshot: () -> KeySnapshot) {
        if (dirty.compareAndSet(false, true)) executor.schedule({ write(snapshot) }, delayMillis, TimeUnit.MILLISECONDS)
    }

    /** Writes the pending image, if any, in the calling thread; a failure is reported to the caller. */
    fun flush(snapshot: () -> KeySnapshot) { if (dirty.get()) write(snapshot, rethrow = true) }

    private fun write(snapshot: () -> KeySnapshot, rethrow: Boolean = false) {
        dirty.set(false)
        val image = snapshot()
        try { synchronized(writeLock) { if (image.version > written) { sink(image.records); written = image.version } } }
        catch (error: Exception) { if (rethrow) throw error }   // the next change schedules a new attempt
    }

    companion object { const val DEFAULT_DELAY_MILLIS = 2_000L }
}
