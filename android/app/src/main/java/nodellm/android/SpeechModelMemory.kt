package nodellm.android

import nodellm.core.LocalModel
import nodellm.core.ModelDescriptor
import nodellm.core.ModelFit
import nodellm.core.ModelMemory
import nodellm.core.RuntimeLimits
import nodellm.core.SpeechMemory
import nodellm.gateway.ActiveSpeechModelRef
import nodellm.gateway.SpeechModelState
import nodellm.gateway.SpeechResidency
import nodellm.gateway.SpeechResidencyDecision
import nodellm.gateway.SpeechResidencyInputs
import nodellm.gateway.SpeechResidencyMode
import nodellm.gateway.SpeechResidencyPolicy

/**
 * RAM verdict and resident estimate of speech-to-text models. Both are ESTIMATE until the speech runtime is measured on the phone.
 * Speech models run beside the chat model (they never unload it), so the verdict compares the estimate with the free RAM now,
 * with no credit for a model being replaced. The resident part follows the residency policy (docs/speech.md, "Residency"): counted
 * while the engine is loaded or pinned by a hands-free session, shown as "loaded on demand" otherwise.
 */
internal object SpeechModelMemory {
    fun assessment(descriptor: ModelDescriptor, availableBytes: Long): Map<String, Any?> {
        val header = requireNotNull(descriptor.speech) { "Not a speech model" }
        val estimate = SpeechMemory.estimate(header, descriptor.bytes)
        val memory = ModelMemory(weightsBytes = descriptor.bytes, kvBytes = null, estimatedBaseBytes = estimate.totalBytes, contextSize = 0,
            ramAvailableBytes = availableBytes, exceedsAvailable = null, metadataVerified = true, computeBytes = 0L)
        return ModelFit.assess(memory) + mapOf("basis" to "ESTIMATE", "reason" to null, "multilingual" to header.multilingual,
            "breakdown" to mapOf("weightsBytes" to estimate.weightsBytes, "kvBytes" to estimate.kvBytes,
                "computeBytes" to estimate.computeBytes, "marginBytes" to estimate.marginBytes))
    }

    /** Estimate of the selected speech model's RAM once loaded (null when none is selected or its record has no speech header). */
    fun estimateBytes(active: ActiveSpeechModelRef?, records: List<LocalModel>): Long? {
        val record = active?.let { ref -> records.find { it.id == ref.id } } ?: return null
        val header = record.descriptor.speech ?: return null
        return SpeechMemory.estimate(header, record.descriptor.bytes).totalBytes
    }

    /**
     * RAM counted as the speech model's now, for display (Status, library): the estimate when the engine is loaded or pinned by a hands-free
     * session (it is, or will be at the next voice turn, in RAM), 0 when it is unloaded and unpinned ("loaded on demand"), null when
     * no speech model is selected. Not what the planners subtract: see [planningReserveBytes].
     */
    fun reservedBytes(active: ActiveSpeechModelRef?, records: List<LocalModel>, residency: SpeechResidency): Long? {
        val estimate = estimateBytes(active, records) ?: return null
        return if (residency.state == SpeechModelState.LOADED || residency.state == SpeechModelState.PINNED) estimate else 0L
    }

    /**
     * RAM the main-model planners subtract from the measured free RAM for the speech model: only the estimate of a model that is not
     * resident yet but will be (pinned by a hands-free session, loaded at the next voice turn). A loaded engine is already out of
     * the measured free RAM, so counting it again would make every verdict too pessimistic; an unloaded, unpinned one is loaded on
     * demand and reserves nothing. Null when no speech model is selected.
     */
    fun planningReserveBytes(active: ActiveSpeechModelRef?, records: List<LocalModel>, residency: SpeechResidency): Long? {
        val estimate = estimateBytes(active, records) ?: return null
        return if (residency.state == SpeechModelState.PINNED) estimate else 0L
    }

    /** Free RAM the main-model planners judge a load against: the available RAM less the reserve of a speech model that is not resident yet ([planningReserveBytes]). */
    fun planningFree(availableBytes: Long, residentBytes: Long?): Long = (availableBytes - (residentBytes ?: 0L)).coerceAtLeast(0L)

    /**
     * The "Keep speech models loaded" verdict (docs/speech.md, "Residency"). Free RAM is measured; the main model and the speech
     * model count only while they are not loaded yet (a loaded model's memory is already out of the free figure, so counting it
     * again would double it); the speech estimate is ESTIMATE.
     */
    fun decision(mode: SpeechResidencyMode, active: ActiveSpeechModelRef?, records: List<LocalModel>, availableBytes: Long?,
                 mainLoaded: Boolean, mainWeightsBytes: Long?, speechLoaded: Boolean): SpeechResidencyDecision =
        SpeechResidencyPolicy.decide(mode, SpeechResidencyInputs(availableBytes = availableBytes,
            mainModelBytes = if (mainLoaded) 0L else mainWeightsBytes ?: 0L,
            speechBytes = if (speechLoaded) 0L else estimateBytes(active, records),
            marginBytes = RuntimeLimits.RUNTIME_MARGIN_BYTES))

    /**
     * The selected speech model as the library and Status list it. `residentBytes` is the RAM counted now (see [reservedBytes]),
     * `estimateBytes` the estimate once loaded, `state` one of none, on_demand, pinned, loaded (see SpeechModelState).
     */
    fun status(active: ActiveSpeechModelRef?, records: List<LocalModel>, residency: SpeechResidency,
               mode: SpeechResidencyMode, decision: SpeechResidencyDecision): Map<String, Any?> =
        mapOf("activeId" to active?.id, "activeName" to active?.displayName, "multilingual" to active?.multilingual,
            "state" to residency.state.wire, "loaded" to residency.loaded, "pins" to residency.pins,
            "idleUnloadSeconds" to residency.idleUnloadMillis / 1000,
            "residencyMode" to mode.wire,
            "residencyDecision" to mapOf("keepLoaded" to decision.keepLoaded, "fits" to decision.fits,
                "marginLeftBytes" to decision.marginLeftBytes, "reason" to decision.reason),
            "residentBytes" to reservedBytes(active, records, residency), "estimateBytes" to estimateBytes(active, records),
            "basis" to "ESTIMATE", "measured" to false, "installed" to records.count { it.descriptor.isSpeechModel })
}
