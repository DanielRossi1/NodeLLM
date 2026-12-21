package nodellm.core

/**
 * When the autotune sweep may run. It is a background measurement: it never starts right after a load, app start or
 * generation, never runs beside the prefix warm-up, queued requests or the master, and never with too little free RAM.
 */
object TuningGate {
    /** Why the master's re-tune is refused now, null when it may start. Thread sweeps time the CPU: on a GPU load they would store GPU timings under the CPU key. */
    fun retuneRefusal(modelLoaded: Boolean, device: InferenceDevice): String? = when {
        !modelLoaded -> "Load the model before tuning its threads."
        device != InferenceDevice.CPU -> "Thread tuning measures the CPU; this model runs on the GPU. Switch the inference device to CPU and reload the model to tune its threads."
        else -> null
    }
    const val LOW_MEMORY = "low-memory"
    const val MODEL_CHANGED = "model-changed"
    const val NO_ROOM_FOR_CONTEXT = "no-room-for-context"
    /** Stop reason: MemAvailable fell by more than [PRESSURE_DROP_BYTES] between two polls while the sweep ran. */
    const val MEMORY_PRESSURE = "memory-pressure"
    const val ERROR = "error"
    /** Free RAM the post-bench check keeps; below it the sweep stops. */
    const val MIN_AVAILABLE_BYTES = 400L shl 20
    /** Stop-free wait: free RAM is not yet steady above the sweep's requirement ([SweepMemoryReadiness]). */
    const val MEMORY_WAIT = "memory-wait"
    /** Stop-free wait: the phone is too hot to start a sweep ([TuningThermal.limitReason]); it ends only by the wait cap. */
    const val THERMAL_WAIT = "thermal-wait"
    const val STARTUP_QUIET_MILLIS = 60_000L
    /** The sweep waits this long after the last generation ended ("after-generation"). */
    const val GENERATION_QUIET_MILLIS = 60_000L
    /** A fall of MemAvailable larger than this between two polls during a bench aborts the sweep (see [MemoryPressure]). */
    const val PRESSURE_DROP_BYTES = 300L shl 20
    const val PRESSURE_POLL_MILLIS = 2_000L

    /**
     * Why the sweep must wait ("startup", "model-loading", "warm-up", "queued-requests", "master-active", "no-context",
     * "after-generation", [THERMAL_WAIT], [MEMORY_WAIT]) or stop ([LOW_MEMORY] when MemAvailable is unknown); null when it may run now.
     * [memoryReady] is the [SweepMemoryReadiness] verdict for [availableBytes]; [thermalReady] is false while the phone is too hot
     * to start (see [TuningThermal.limitReason]). [loading] is true while a model load or switch runs:
     * its MemAvailable swings must not start a sweep. [warmingUp] is true while
     * the prefix warm-up runs outside the request queue, so the sweep never shares its prefill. [contextAllocated] is false
     * until the first generation creates the inference context; the tuner never creates it. [sinceGenerationMillis] is null
     * when no generation has ended yet.
     */
    fun blocker(sinceStartMillis: Long, queued: Boolean, masterActive: Boolean, availableBytes: Long, memoryReady: Boolean, thermalReady: Boolean,
                warmingUp: Boolean = false, contextAllocated: Boolean = true, sinceGenerationMillis: Long? = null,
                loading: Boolean = false): String? = when {
        sinceStartMillis < STARTUP_QUIET_MILLIS -> "startup"
        loading -> "model-loading"
        warmingUp -> "warm-up"
        queued -> "queued-requests"
        masterActive -> "master-active"
        !contextAllocated -> "no-context"
        sinceGenerationMillis != null && sinceGenerationMillis < GENERATION_QUIET_MILLIS -> "after-generation"
        availableBytes < 0 -> LOW_MEMORY
        !thermalReady -> THERMAL_WAIT
        !memoryReady -> MEMORY_WAIT
        else -> null
    }

    /** True when free RAM leaves the safe margin; an unknown value (negative) counts as no margin. */
    fun hasMargin(availableBytes: Long): Boolean = availableBytes >= MIN_AVAILABLE_BYTES

    /** True when MemAvailable fell by more than [PRESSURE_DROP_BYTES] since the previous poll; unknown values (negative) never count. */
    fun pressureDrop(previousBytes: Long, currentBytes: Long): Boolean =
        previousBytes >= 0 && currentBytes >= 0 && previousBytes - currentBytes > PRESSURE_DROP_BYTES

    /**
     * A measured result may be stored only while the model it was measured for is still the loaded one. [loadedKey] is the key
     * of the model loaded when the result is about to be stored (null when none is loaded or it is unknown).
     */
    fun mayStore(startedKey: String, loadedKey: String?): Boolean = loadedKey == startedKey

    /** The stop reason recorded for a sweep that threw: the guards keep their own reasons, anything else is [ERROR]. */
    fun stopReason(error: Exception): String = when (error.message) {
        LOW_MEMORY -> LOW_MEMORY; MODEL_CHANGED -> MODEL_CHANGED; NO_ROOM_FOR_CONTEXT -> NO_ROOM_FOR_CONTEXT; else -> ERROR
    }
}
