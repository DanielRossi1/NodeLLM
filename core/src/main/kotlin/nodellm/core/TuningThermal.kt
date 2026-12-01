package nodellm.core

/** One thermal sample: PowerManager status, thermal headroom (NaN when the platform does not report it) and the hottest CPU sensor. */
data class ThermalReading(val status: Int, val headroom: Double, val cpuCelsius: Double?)

/** Thermal gate of the tuner: pure policy, the Android adapter only supplies readings. A reason means the sweep must stop. */
object TuningThermal {
    /** PowerManager status SEVERE (3) or worse stops tuning; MODERATE (2) is normal load on this phone. */
    const val STATUS_SEVERE = 3
    /** getThermalHeadroom is 1.0 at the throttling point; a value at or above this margin stops the sweep. */
    const val HEADROOM_LIMIT = 0.95
    /** A rise of this many degrees during one sweep means the device is heating under the measurement itself. */
    const val RISE_LIMIT_C = 25.0
    /** Absolute safety cap, well above the normal load of this phone (60–74 °C under inference). */
    const val CAP_C = 85.0
    /** The platform is polled at most this often; between polls the last reading is reused. */
    const val POLL_MILLIS = 10_000L

    /** Returns the first limit that the reading crosses, or null when tuning may continue. [startCelsius] is the CPU reading at sweep start. */
    fun limitReason(reading: ThermalReading, startCelsius: Double?): String? {
        val cpu = reading.cpuCelsius
        return when {
            reading.status >= STATUS_SEVERE -> "status"
            reading.headroom.isFinite() && reading.headroom >= HEADROOM_LIMIT -> "headroom"
            cpu != null && cpu >= CAP_C -> "cap"
            cpu != null && startCelsius != null && cpu - startCelsius > RISE_LIMIT_C -> "rise"
            else -> null
        }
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
}
