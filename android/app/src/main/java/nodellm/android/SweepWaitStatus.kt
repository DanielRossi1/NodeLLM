package nodellm.android

import nodellm.core.StartPoll
import nodellm.core.TuningGate
import nodellm.core.TuningThermal

/** The status page's view of a sweep that waits: free RAM against its requirement, or a hot phone with its thermal band; null when it is not waiting. */
fun sweepWaitStatus(poll: StartPoll, band: String): Map<String, Any?>? = when (poll.blocker) {
    TuningGate.MEMORY_WAIT -> mapOf("reason" to poll.blocker, "hold" to poll.memory.hold.name, "availableBytes" to poll.memory.availableBytes,
        "requiredBytes" to poll.memory.requiredBytes, "windowSamples" to poll.memory.windowSamples, "newestAgeMillis" to poll.memory.newestAgeMillis,
        "spanMillis" to poll.memory.spanMillis, "worstFallBytesPer10Seconds" to poll.memory.worstFallBytesPer10Seconds)
    TuningGate.THERMAL_WAIT -> mapOf("reason" to poll.blocker, "band" to band, "cpuCelsius" to TuningThermal.usable(poll.thermal.cpuCelsius))
    else -> null
}
