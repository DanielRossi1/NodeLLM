package nodellm.gateway

/**
 * Keeps one expensive object (a loaded model) resident while work is queued, running or pinned, and releases it after [idleMillis]
 * of nothing. Counting is explicit: [queued] must be balanced by exactly one [settled]; [pin] returns a handle that releases itself once.
 * The release never races a queued or running job because the count covers the whole span from queueing to settling.
 * [keep] is an external decision that overrides the timer (for example "enough free RAM to stay loaded").
 */
class IdleResident<T : AutoCloseable>(private val tasks: DelayedTasks, private val idleMillis: Long, private val keep: () -> Boolean = { false }) : AutoCloseable {
    private var value: T? = null
    private var key: String? = null
    private var closed = false
    private var outstanding = 0
    private var pins = 0
    private var cancelIdle: (() -> Unit)? = null
    private var token = 0L

    /** The resident value for [wanted], creating it with [create] (outside the lock) when none is resident or the key changed. */
    fun acquire(wanted: String, create: () -> T): T {
        synchronized(this) {
            check(!closed) { CLOSED }
            value?.takeIf { key == wanted }?.let { return it }
            release()
        }
        val created = create()
        synchronized(this) {
            if (closed) { created.close(); throw IllegalStateException(CLOSED) }
            value = created; key = wanted
        }
        return created
    }

    @Synchronized fun queued() { outstanding++; disarm() }

    @Synchronized fun settled() {
        check(outstanding > 0) { "settled without a queued job" }
        outstanding--
        armIfFree()
    }

    @Synchronized fun pin(): AutoCloseable {
        pins++; disarm()
        var released = false
        return AutoCloseable { synchronized(this@IdleResident) { if (!released) { released = true; pins--; armIfFree() } } }
    }

    @Synchronized fun resident(): Boolean = value != null
    @Synchronized fun pinCount(): Int = pins
    @Synchronized fun queuedCount(): Int = outstanding

    @Synchronized override fun close() { closed = true; disarm(); release(); tasks.close() }

    private fun armIfFree() {
        disarm()
        if (outstanding > 0 || pins > 0 || value == null || keep()) return
        val armed = token
        cancelIdle = tasks.after(idleMillis) { onIdle(armed) }
    }

    private fun disarm() { token++; cancelIdle?.invoke(); cancelIdle = null }

    private fun onIdle(armed: Long) = synchronized(this) {
        if (armed != token) return@synchronized
        cancelIdle = null
        if (outstanding == 0 && pins == 0 && !keep()) release()
    }

    private fun release() { value?.close(); value = null; key = null }

    companion object { const val CLOSED = "Resident object closed" }
}
