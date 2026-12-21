package nodellm.gateway

import java.util.Locale

/** Master setting "Keep speech models loaded" (docs/speech.md, "Residency"). The wire names are stored and shown in Status. */
enum class SpeechResidencyMode(val wire: String) {
    /** Kept loaded when the RAM plan says it fits beside the main model with the safety margin; otherwise on demand. */
    AUTOMATIC("automatic"),
    /** Never unloaded by the idle timer, even when the plan says it does not fit (Status warns). */
    ALWAYS("always"),
    /** Unloaded five minutes after the last use, as before. */
    ON_DEMAND("on_demand");

    companion object {
        val DEFAULT = AUTOMATIC
        fun parse(value: String?): SpeechResidencyMode? = entries.firstOrNull { it.wire == value }
    }
}

/**
 * RAM facts the residency decision reads, in bytes. [availableBytes] is the measured free RAM (null when unknown),
 * [mainModelBytes] what the main model still has to take (0 when it is loaded: its memory is already in the free figure),
 * [speechBytes] the speech model's resident estimate (null when none is selected), [marginBytes] the safety margin.
 */
data class SpeechResidencyInputs(val availableBytes: Long?, val mainModelBytes: Long, val speechBytes: Long?, val marginBytes: Long)

/** [keepLoaded] is what the holder applies; [fits] is null when the RAM plan cannot tell; [marginLeftBytes] is the room left after the margin. */
data class SpeechResidencyDecision(val keepLoaded: Boolean, val fits: Boolean?, val marginLeftBytes: Long?, val reason: String)

object SpeechResidencyPolicy {
    private const val IDLE_TEXT = "unloaded after 5 minutes idle"

    fun decide(mode: SpeechResidencyMode, inputs: SpeechResidencyInputs): SpeechResidencyDecision {
        val speech = inputs.speechBytes ?: return SpeechResidencyDecision(false, null, null, "No speech model is selected")
        if (mode == SpeechResidencyMode.ON_DEMAND) return SpeechResidencyDecision(false, null, null, "On demand: $IDLE_TEXT")
        val available = inputs.availableBytes
        if (available == null) {
            val reason = if (mode == SpeechResidencyMode.ALWAYS) "Always: free RAM is unknown, kept loaded anyway" else "Free RAM is unknown: $IDLE_TEXT"
            return SpeechResidencyDecision(mode == SpeechResidencyMode.ALWAYS, null, null, reason)
        }
        val left = available - inputs.mainModelBytes - speech - inputs.marginBytes
        val fits = left >= 0
        val mainNote = if (inputs.mainModelBytes > 0) ", main model not loaded yet" else ""
        val reason = when {
            mode == SpeechResidencyMode.ALWAYS && fits -> "Always: fits with ${gigabytes(left)} margin$mainNote"
            mode == SpeechResidencyMode.ALWAYS -> "Always: would leave less than the safety margin, kept loaded anyway"
            fits -> "Automatic: fits with ${gigabytes(left)} margin$mainNote"
            else -> "Automatic: would leave less than the safety margin, $IDLE_TEXT"
        }
        return SpeechResidencyDecision(keepLoaded = mode == SpeechResidencyMode.ALWAYS || fits, fits = fits, marginLeftBytes = left, reason = reason)
    }

    private fun gigabytes(bytes: Long): String = String.format(Locale.ROOT, "%.1f GB", bytes / 1_000_000_000.0)
}
