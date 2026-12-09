package nodellm.core

/**
 * Timing side of an ADPF hint session (PerformanceHintManager). The platform adapter calls [onWork] at every token or prefill
 * chunk boundary; it returns the duration to report with reportActualWorkDuration and, when the expected duration drifted, a new
 * target for updateTargetWorkDuration. Pure policy, so the cadence is verified on the host.
 */
class AdpfPacing(private val idleGapNanos: Long = IDLE_GAP_NANOS) {
    /** [actualNanos] is the work duration to report; [newTargetNanos] is non-null only when the session target must change. */
    data class Report(val actualNanos: Long, val newTargetNanos: Long?)

    private var previous = -1L
    private var average = 0.0
    private var target = 0L

    /** Forget the running average, e.g. at the start of a new request (the first boundary after a pause reports nothing). */
    @Synchronized fun reset() { previous = -1L }

    /** [nowNanos] is a monotonic clock. The first boundary of a run and any gap above the idle gap start a new interval. */
    @Synchronized fun onWork(nowNanos: Long): Report? {
        val last = previous
        previous = nowNanos
        if (last < 0 || nowNanos - last > idleGapNanos || nowNanos <= last) return null
        val actual = nowNanos - last
        average = if (average == 0.0) actual.toDouble() else average + (actual - average) * SMOOTHING
        val wanted = (average * TARGET_HEADROOM).toLong()
        val change = target == 0L || kotlin.math.abs(wanted - target).toDouble() / target > RETARGET_RATIO
        if (change) target = wanted
        return Report(actual, if (change) wanted else null)
    }

    companion object {
        /** A pause longer than this between boundaries is idle time, not work. */
        const val IDLE_GAP_NANOS = 2_000_000_000L
        const val SMOOTHING = 0.2
        /** The target sits slightly above the average so a normal token is "on time". */
        const val TARGET_HEADROOM = 1.1
        const val RETARGET_RATIO = 0.2

        /** Power-efficient scheduling suits long streamed passes and a device that is warm already (API 35 setPreferPowerEfficiency). */
        fun preferPowerEfficiency(streaming: Boolean, band: ThermalBand): Boolean = streaming || band.level >= ThermalBand.WARM.level
    }
}
