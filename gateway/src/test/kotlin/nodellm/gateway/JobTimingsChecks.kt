package nodellm.gateway

import nodellm.core.FinishReason
import nodellm.core.GenerationOutcome
import nodellm.core.GenerationTimings

/** Job results carry the same timing fields as conversation turns: decode speed needs completionTokens next to decodeMs. */
fun main() {
    val measured = GenerationOutcome(FinishReason.STOP, promptTokens = 485, completionTokens = 120,
        timings = GenerationTimings(prefillMs = 3700, decodeMs = 8000, reasoningTokens = 10, reusedTokens = 0, majorFaults = 42))
    val view = measured.timingsView() ?: error("timings missing")
    check(view["prefillMs"] == 3700 && view["decodeMs"] == 8000 && view["majorFaults"] == 42) { "$view" }
    check(view["promptTokens"] == 485 && view["completionTokens"] == 120) { "$view" }
    check(GenerationOutcome(FinishReason.CANCELLED, 0, 0).timingsView() == null) { "no runtime timings must stay absent" }
    check(GenerationTimings(1, 2, 3, 4).view()["majorFaults"] == 0)
    // Phase split: prefill and decode faults are reported next to the total; the restore is the rest of the total.
    val phased = GenerationTimings(prefillMs = 3700, decodeMs = 8000, reasoningTokens = 0, reusedTokens = 0, majorFaults = 42,
        prefillMajorFaults = 30, decodeMajorFaults = 9)
    val phasedView = GenerationOutcome(FinishReason.STOP, 485, 120, timings = phased).timingsView() ?: error("timings missing")
    check(phasedView["prefillMajorFaults"] == 30 && phasedView["decodeMajorFaults"] == 9 && phasedView["majorFaults"] == 42) { "$phasedView" }
    check(runCatching { GenerationTimings(1, 2, 3, 4, decodeMajorFaults = -1) }.isFailure) { "negative phase faults are refused" }
    println("Job timings checks passed: job results report prefill, decode, token counts and storage faults")
}
