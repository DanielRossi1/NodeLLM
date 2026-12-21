package nodellm.core

/**
 * One thermal sample: PowerManager status, thermal headroom (NaN when the platform does not report it), the hottest CPU
 * sensor and its name (diagnostics only: the policy never reads it).
 */
data class ThermalReading(val status: Int, val headroom: Double, val cpuCelsius: Double?, val cpuSensor: String? = null)

/** Thermal gate of the tuner: pure policy, the Android adapter only supplies readings. A reason means the sweep must stop. */
object TuningThermal {
    /** PowerManager status SEVERE (3) or worse stops tuning; MODERATE (2) is normal load on this phone. */
    const val STATUS_SEVERE = 3
    /** getThermalHeadroom is 1.0 at the throttling point; a value at or above this margin stops the sweep. */
    const val HEADROOM_LIMIT = 0.95
    /**
     * A run that ends at or above this CPU reading stops the sweep. Burst benchmarks heat one CPU zone sensor by 24–32 °C within
     * seconds even on an idle phone, so the rise alone says nothing about danger and no rise limit exists; the end level is what
     * matters. 80 °C was chosen on 16 Dec 2026 from the device runs (startC/endC/riseC, sensor cpu-1-x and cpu-1-0-usr):
     * 40.7/67.1, 41.5/65.9, 41.1/67.8, 42.2/76.4, 41.8/72.5, 42.6/72.9, 43.0/74.0, 42.2/69.0. A normal sweep then completes,
     * while a run that really approaches the 85 °C cap still stops. Provisional until more logged sweeps confirm it.
     */
    const val END_LIMIT_C = 80.0
    /**
     * A run starts only when the CPU is at or below this reading; a hotter CPU is waited on. Invariant: START_LIMIT_C plus the
     * largest typical burst rise of the 16 Dec 2026 runs (31.8 °C) must stay below [END_LIMIT_C]: 48 + 31.8 = 79.8 < 80, so a
     * run that starts at the limit does not end at the end limit by burst alone. The invariant is checked in
     * TuningThermalChecks. The single 34.2 °C rise (42.2 → 76.4 °C) is an outlier that a 48 °C start would stop at the end
     * limit, which is the intended safe outcome. Provisional, like [END_LIMIT_C].
     */
    const val START_LIMIT_C = 48.0
    /** Longest wait for a cool CPU before one candidate; when it elapses the sweep ends as KEPT with "thermal:cooldown-timeout". */
    const val COOL_WAIT_MILLIS = 3 * 60_000L
    /** Absolute safety cap, well above the normal load of this phone (60–74 °C under inference). Never relaxed. */
    const val CAP_C = 85.0
    /** The platform is polled at most this often; between polls the last reading is reused. */
    const val POLL_MILLIS = 10_000L
    /** Upper end of a plausible CPU sensor reading; the same bound the sysfs reader accepts. */
    const val MAX_SENSOR_C = 150.0

    /** A CPU reading that can be used: finite, above 0 and within the sensor range. NaN, 0 and out-of-range values mean "not reported". */
    fun usable(celsius: Double?): Double? = celsius?.takeIf { it.isFinite() && it > 0.0 && it <= MAX_SENSOR_C }

    /**
     * Heat added between two usable readings, or null when either is missing. Diagnostic only: it is logged per run (riseC) and
     * never stops tuning, because a core sensor follows the load and every all-thread run rises by more than 25 °C from idle.
     */
    fun rise(startCelsius: Double?, endCelsius: Double?): Double? {
        val start = usable(startCelsius) ?: return null
        val end = usable(endCelsius) ?: return null
        return end - start
    }

    /** The reading when it is usable and above [START_LIMIT_C] (the next candidate must wait for it to cool); null otherwise. */
    fun aboveStartLimit(celsius: Double?): Double? = usable(celsius)?.takeIf { it > START_LIMIT_C }

    /** The absolute limits (status, headroom, cap) that refuse a sweep or hold its start. */
    fun limitReason(reading: ThermalReading): String? {
        val cpu = usable(reading.cpuCelsius)
        return when {
            reading.status >= STATUS_SEVERE -> "status"
            reading.headroom.isFinite() && reading.headroom >= HEADROOM_LIMIT -> "headroom"
            cpu != null && cpu >= CAP_C -> "cap"
            else -> null
        }
    }

    /** Returns the limit that ends a run, or null when tuning may continue: the absolute limits, then the end level ([END_LIMIT_C]). */
    fun runLimitReason(reading: ThermalReading): String? {
        limitReason(reading)?.let { return it }
        val cpu = usable(reading.cpuCelsius) ?: return null
        return if (cpu >= END_LIMIT_C) "end" else null
    }

    /** Total time a sweep may wait for a cool phone ("thermal-wait") before it ends; the wait does not restart once cool. */
    const val WAIT_CAP_MILLIS = 30 * 60_000L
}

/**
 * Sums the time a sweep spends in thermal-wait across its polls: the interval between two consecutive waiting polls counts,
 * an interval that starts or ends outside a wait does not. [observe] reports true only while waiting and past [capMillis].
 */
class ThermalWaitBudget(private val capMillis: Long = TuningThermal.WAIT_CAP_MILLIS) {
    private var waitedMillis = 0L
    private var lastAtMillis: Long? = null
    private var lastHeld = false

    /**
     * [waiting] is this budget's own wait. [held] is any hold on the sweep at this poll (default: the same wait): time counts when
     * the previous poll was held, so a blocker that flips between two waits (thermal and memory) cannot keep either budget from running out.
     */
    fun observe(nowMillis: Long, waiting: Boolean, held: Boolean = waiting): Boolean {
        val previous = lastAtMillis
        if (waiting && lastHeld && previous != null) waitedMillis += nowMillis - previous
        lastAtMillis = nowMillis
        lastHeld = held
        return waiting && waitedMillis > capMillis
    }
}

/** Reuses the last reading for [intervalMillis]; the sampler (a platform call) runs at most once per interval. */
class ThermalPoll(private val intervalMillis: Long = TuningThermal.POLL_MILLIS) {
    private var last: ThermalReading? = null
    private var takenAt = 0L

    @Synchronized fun read(now: Long, sample: () -> ThermalReading): ThermalReading {
        val cached = last
        if (cached != null && now - takenAt < intervalMillis) return cached
        return sample().also { last = it; takenAt = now }
    }

    /** Drops the cached reading so the next [read] samples the platform; used before a run and at its end, whose readings must be fresh. */
    @Synchronized fun clear() { last = null }
}
