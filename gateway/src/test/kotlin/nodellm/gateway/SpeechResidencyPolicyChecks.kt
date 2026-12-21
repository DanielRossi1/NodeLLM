package nodellm.gateway

import nodellm.core.RuntimeLimits

/**
 * The "Keep speech models loaded" decision per mode and RAM input (docs/speech.md, "Residency"). Pure arithmetic: the RAM
 * figures are the inputs, so no phone is needed for these checks.
 */
fun main() {
    val margin = RuntimeLimits.RUNTIME_MARGIN_BYTES
    val speech = 500_000_000L
    fun inputs(available: Long?, main: Long = 0L, speechBytes: Long? = speech) = SpeechResidencyInputs(available, main, speechBytes, margin)

    check(SpeechResidencyMode.parse("automatic") == SpeechResidencyMode.AUTOMATIC && SpeechResidencyMode.DEFAULT == SpeechResidencyMode.AUTOMATIC)
    check(SpeechResidencyMode.parse("always") == SpeechResidencyMode.ALWAYS && SpeechResidencyMode.parse("on_demand") == SpeechResidencyMode.ON_DEMAND)
    check(SpeechResidencyMode.parse("sometimes") == null && SpeechResidencyMode.parse(null) == null && SpeechResidencyMode.parse("Always") == null)

    // Automatic: fits when free RAM covers the speech estimate, the main model's remaining need and the margin.
    val roomy = SpeechResidencyPolicy.decide(SpeechResidencyMode.AUTOMATIC, inputs(available = speech + margin + 1_400_000_000L))
    check(roomy.keepLoaded && roomy.fits == true && roomy.marginLeftBytes == 1_400_000_000L) { "automatic keeps a fitting model: $roomy" }
    check(roomy.reason == "Automatic: fits with 1.4 GB margin") { "reason names the margin left: ${roomy.reason}" }
    val exact = SpeechResidencyPolicy.decide(SpeechResidencyMode.AUTOMATIC, inputs(available = speech + margin))
    check(exact.keepLoaded && exact.marginLeftBytes == 0L) { "exactly the margin still fits" }
    val tight = SpeechResidencyPolicy.decide(SpeechResidencyMode.AUTOMATIC, inputs(available = speech + margin - 1))
    check(!tight.keepLoaded && tight.fits == false && tight.marginLeftBytes == -1L) { "one byte short does not fit: $tight" }
    check(tight.reason.startsWith("Automatic: would leave less than the safety margin") && tight.reason.contains("unloaded after 5 minutes idle")) { tight.reason }

    // The main model not loaded yet is reserved (weights only), and the reason says so.
    val notLoaded = SpeechResidencyPolicy.decide(SpeechResidencyMode.AUTOMATIC, inputs(available = speech + margin + 2_000_000_000L, main = 1_000_000_000L))
    check(notLoaded.keepLoaded && notLoaded.marginLeftBytes == 1_000_000_000L && notLoaded.reason.endsWith("main model not loaded yet")) { "$notLoaded" }
    val mainBlocks = SpeechResidencyPolicy.decide(SpeechResidencyMode.AUTOMATIC, inputs(available = speech + margin + 500_000_000L, main = 1_000_000_000L))
    check(!mainBlocks.keepLoaded) { "a main model that would not fit beside the speech model keeps the speech model on demand" }

    // Always: kept loaded even when the plan says it does not fit; the reason says so, and fits stays truthful.
    val alwaysShort = SpeechResidencyPolicy.decide(SpeechResidencyMode.ALWAYS, inputs(available = 0L))
    check(alwaysShort.keepLoaded && alwaysShort.fits == false && alwaysShort.reason == "Always: would leave less than the safety margin, kept loaded anyway") { "$alwaysShort" }
    val alwaysFits = SpeechResidencyPolicy.decide(SpeechResidencyMode.ALWAYS, inputs(available = speech + margin + 1_000_000_000L))
    check(alwaysFits.keepLoaded && alwaysFits.reason == "Always: fits with 1.0 GB margin") { alwaysFits.reason }

    // On demand: never kept, whatever the RAM.
    val onDemand = SpeechResidencyPolicy.decide(SpeechResidencyMode.ON_DEMAND, inputs(available = 16_000_000_000L))
    check(!onDemand.keepLoaded && onDemand.fits == null && onDemand.reason == "On demand: unloaded after 5 minutes idle") { "$onDemand" }

    // No speech model selected, or unknown free RAM.
    val none = SpeechResidencyPolicy.decide(SpeechResidencyMode.ALWAYS, inputs(available = 16_000_000_000L, speechBytes = null))
    check(!none.keepLoaded && none.reason == "No speech model is selected") { "$none" }
    val unknown = SpeechResidencyPolicy.decide(SpeechResidencyMode.AUTOMATIC, inputs(available = null))
    check(!unknown.keepLoaded && unknown.fits == null && unknown.reason.startsWith("Free RAM is unknown")) { "$unknown" }
    val unknownAlways = SpeechResidencyPolicy.decide(SpeechResidencyMode.ALWAYS, inputs(available = null))
    check(unknownAlways.keepLoaded && unknownAlways.fits == null) { "$unknownAlways" }

    println("Speech residency policy checks passed: modes, margin boundary, main model reserve, unknown RAM, no speech model")
}
