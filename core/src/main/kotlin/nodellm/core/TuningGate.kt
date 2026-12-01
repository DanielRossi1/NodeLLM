package nodellm.core

/**
 * When the autotune sweep may run. It is a background measurement: it never starts right after a load or app start,
 * never runs beside the prefix warm-up, queued requests or the master, and never with too little free RAM.
 */
object TuningGate {
    const val LOW_MEMORY = "low-memory"
    const val MODEL_CHANGED = "model-changed"
    const val ERROR = "error"
    const val MIN_AVAILABLE_BYTES = 400L shl 20
    const val STARTUP_QUIET_MILLIS = 60_000L

    /**
     * Why the sweep must wait ("startup", "warm-up", "queued-requests", "master-active") or stop ([LOW_MEMORY]); null when it may
     * run now. [warmingUp] is true while the prefix warm-up runs outside the request queue, so the sweep never shares its prefill.
     */
    fun blocker(sinceStartMillis: Long, queued: Boolean, masterActive: Boolean, availableBytes: Long, warmingUp: Boolean = false): String? = when {
        sinceStartMillis < STARTUP_QUIET_MILLIS -> "startup"
        warmingUp -> "warm-up"
        queued -> "queued-requests"
        masterActive -> "master-active"
        !hasMargin(availableBytes) -> LOW_MEMORY
        else -> null
    }

    /** True when free RAM leaves the safe margin; an unknown value (negative) counts as no margin. */
    fun hasMargin(availableBytes: Long): Boolean = availableBytes >= MIN_AVAILABLE_BYTES

    /**
     * A measured result may be stored only while the model it was measured for is still the loaded one. [loadedKey] is the key
     * of the model loaded when the result is about to be stored (null when none is loaded or it is unknown).
     */
    fun mayStore(startedKey: String, loadedKey: String?): Boolean = loadedKey == startedKey

    /** The stop reason recorded for a sweep that threw: the low-memory guard keeps its own reason, anything else is [ERROR]. */
    fun stopReason(error: Exception): String = if (error.message == LOW_MEMORY) LOW_MEMORY else ERROR
}
