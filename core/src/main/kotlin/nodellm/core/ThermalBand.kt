package nodellm.core

/**
 * Four-level thermal state for the inference loop. [level] is the value shared with native code (one atomic int, see
 * docs/decode-speed.md "Runtime signals"). The native loop applies [maxThreadsMinus] and [pauseMillis]; the Kotlin side only classifies.
 */
enum class ThermalBand(val level: Int, val maxThreadsMinus: Int, val pauseMillis: Int, val capsThreads: Int?, val stopsWarmUp: Boolean) {
    NORMAL(0, 0, 0, null, false),
    WARM(1, 0, 0, null, false),
    /** One thread fewer and a short pause per token. */
    HOT(2, 1, 5, null, false),
    /** Two threads, a longer pause per token, and no background warm-up. */
    CRITICAL(3, 0, 30, 2, true);

    companion object { fun of(level: Int): ThermalBand = entries.firstOrNull { it.level == level } ?: NORMAL }
}

/**
 * Classifies PowerManager status and getThermalHeadroom(10 s) into a [ThermalBand]. Pure policy: the platform adapter supplies
 * readings every few seconds. The band rises at once and falls one band at a time, only when the headroom is
 * [HYSTERESIS] below the band's entry threshold, so a reading that hovers on a limit does not flap the thread count.
 */
class ThermalBands {
    companion object {
        const val WARM_HEADROOM = 0.80
        const val HOT_HEADROOM = 0.95
        const val CRITICAL_HEADROOM = 1.0
        const val HYSTERESIS = 0.05
        /** PowerManager statuses: 2 MODERATE, 3 SEVERE, 4 CRITICAL or worse. */
        const val STATUS_MODERATE = 2
        const val STATUS_SEVERE = 3
        const val STATUS_CRITICAL = 4

        /** The band a single reading asks for, ignoring history. A NaN headroom (not reported) leaves only the status. */
        fun raw(status: Int, headroom: Double): ThermalBand {
            val value = if (headroom.isNaN()) 0.0 else headroom
            return when {
                status >= STATUS_CRITICAL || value >= CRITICAL_HEADROOM -> ThermalBand.CRITICAL
                status >= STATUS_SEVERE || value >= HOT_HEADROOM -> ThermalBand.HOT
                status >= STATUS_MODERATE || value >= WARM_HEADROOM -> ThermalBand.WARM
                else -> ThermalBand.NORMAL
            }
        }

        private fun entry(band: ThermalBand): Double = when (band) {
            ThermalBand.CRITICAL -> CRITICAL_HEADROOM; ThermalBand.HOT -> HOT_HEADROOM; ThermalBand.WARM -> WARM_HEADROOM; ThermalBand.NORMAL -> 0.0
        }
    }

    @Volatile var band: ThermalBand = ThermalBand.NORMAL; private set

    @Synchronized fun update(status: Int, headroom: Double): ThermalBand {
        val wanted = raw(status, headroom)
        val current = band
        band = when {
            wanted.level >= current.level -> wanted
            // Falling: one band at a time, and only once the headroom clearly left the current band's threshold.
            headroom.isNaN() || headroom < entry(current) - HYSTERESIS -> ThermalBand.entries[maxOf(current.level - 1, wanted.level)]
            else -> current
        }
        return band
    }
}
