package nodellm.core

/**
 * MemAvailable watch for one thread sweep. It counts only while a bench runs: [arm] takes the baseline when the bench starts and
 * [disarm] takes a last sample when it ends. Swings of a model load or unload fall outside that window and never count. Within
 * the window, a poll that shows a fall above [TuningGate.PRESSURE_DROP_BYTES] since the previous poll sets [tripped], which stays
 * true for the rest of the sweep. [read] returns null when MemAvailable cannot be read; such a poll changes nothing.
 */
class MemoryPressure(private val read: () -> Long?) {
    private var previous: Long? = null
    private var armed = false

    @Volatile var tripped: Boolean = false
        private set

    /** Starts watching a bench; the baseline is the MemAvailable read now. */
    @Synchronized fun arm() {
        armed = true
        previous = read()
    }

    /** Ends the watch of a bench with one last sample, so a fall in the bench's final moments still counts. */
    @Synchronized fun disarm() {
        poll()
        armed = false
        previous = null
    }

    /** Takes one sample while armed (about every [TuningGate.PRESSURE_POLL_MILLIS]) and returns [tripped]; unarmed polls read nothing. */
    @Synchronized fun poll(): Boolean {
        if (tripped || !armed) return tripped
        val current = read() ?: return false
        val before = previous
        previous = current
        if (before != null && TuningGate.pressureDrop(before, current)) tripped = true
        return tripped
    }
}
