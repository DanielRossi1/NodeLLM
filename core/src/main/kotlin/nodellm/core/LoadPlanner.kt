package nodellm.core

/**
 * Chooses how a load runs from the RAM measured right before it: resident when the estimate fits the resident budget
 * ([ResidentBudget], the same rule the UI verdicts use), streamed when only streaming fits the measured free RAM, and a
 * refusal with the numbers when neither does. A resident load the estimate rejects is never attempted, and a load whose
 * KV layout is unknown is resident only when its weights alone fit the resident budget; streaming needs a known layout.
 */
object LoadPlanner {
    /** [maximumTokens] is null for manual presets, which keep their own output limit. [notice] explains a streamed load. */
    data class Plan(val context: Int, val streamed: Boolean, val maximumTokens: Int?, val notice: String?)

    const val STREAMED_NOTICE = "The model needs more RAM than is free when resident, so its weights are streamed from storage. Responses are slower."

    /** [totalBytes] is the device's total RAM; it bounds the resident budget (see [ResidentBudget]). */
    fun plan(descriptor: ModelDescriptor, cache: KvCacheMode, availableBytes: Long, totalBytes: Long, loaded: AutomaticLimits.Loaded?,
             automatic: Boolean, requestedContext: Int, streamingRequested: Boolean): Plan {
        val credit = loaded?.releasedBytes ?: 0L
        return if (automatic) automaticPlan(descriptor, cache, availableBytes, totalBytes, loaded, streamingRequested)
        else manualPlan(descriptor, cache, availableBytes, totalBytes, credit, requestedContext, streamingRequested)
    }

    private fun automaticPlan(descriptor: ModelDescriptor, cache: KvCacheMode, available: Long, total: Long, loaded: AutomaticLimits.Loaded?,
                              streamingRequested: Boolean): Plan {
        val limits = AutomaticLimits.compute(descriptor, cache, available, loaded, streamed = streamingRequested, totalBytes = total)
        if (limits.fits == null) return unknownLayoutPlan(descriptor, available, total, loaded, limits, streamingRequested)
        if (limits.fits) return Plan(limits.contextSize, streamingRequested, limits.maximumTokens, null)
        val released = loaded?.releasedBytes ?: 0L
        if (streamingRequested) throw refusal(descriptor, cache, available, streamed = true, released)
        val streamed = AutomaticLimits.compute(descriptor, cache, available, loaded, streamed = true)
        if (streamed.fits != true) throw refusal(descriptor, cache, available, streamed = true, released)
        return Plan(streamed.contextSize, true, streamed.maximumTokens, STREAMED_NOTICE)
    }

    /** Without a KV layout the RAM need is unknown: resident only when the weights and margin fit, never streamed. */
    private fun unknownLayoutPlan(descriptor: ModelDescriptor, available: Long, total: Long, loaded: AutomaticLimits.Loaded?,
                                  limits: AutomaticLimits.Limits, streamingRequested: Boolean): Plan {
        val credit = loaded?.releasedBytes ?: 0L
        val weights = if (loaded?.sameModel == true) 0L else descriptor.bytes
        if (!streamingRequested && residentWithinBounds(weights, available, total, credit)) return Plan(limits.contextSize, false, limits.maximumTokens, null)
        throw IllegalStateException("Cannot check the RAM for ${descriptor.name ?: "this model"}: its KV cache layout " +
            "(architecture ${descriptor.architecture ?: "unknown"}) is not supported by the memory estimate, and the weights, " +
            "${descriptor.bytes shr 20} MiB, do not fit resident RAM (${ResidentBudget.bytes(available, total) shr 20} MiB budget). " +
            "Choose a smaller model or one of a supported architecture.")
    }

    private fun manualPlan(descriptor: ModelDescriptor, cache: KvCacheMode, available: Long, total: Long, credit: Long, requested: Int,
                           streamingRequested: Boolean): Plan {
        if (!streamingRequested) {
            val resident = ModelMemory.estimate(descriptor, requested, available, true, cache, credit = credit, totalBytes = total)
            if (resident.fit == "LIKELY_FITS") return Plan(requested, false, null, null)
            if (resident.fit == "UNKNOWN" && residentWithinBounds(descriptor.bytes, available, total, credit)) return Plan(requested, false, null, null)
        }
        val streamed = ModelMemory.estimate(descriptor, requested, available, true, cache, streamed = true, credit = credit)
        if (streamed.fit != "FITS_WITH_STREAMING") throw refusal(descriptor, cache, available, streamed = true, credit)
        return Plan(requested, true, null, if (streamingRequested) null else STREAMED_NOTICE)
    }

    /** Weights plus the runtime margin within the resident budget, plus what the loaded instance releases. */
    private fun residentWithinBounds(weights: Long, available: Long, total: Long, credit: Long): Boolean {
        val budget = runCatching { Math.addExact(ResidentBudget.bytes(available, total), credit) }.getOrDefault(Long.MAX_VALUE)
        return runCatching { Math.addExact(weights, RuntimeLimits.RUNTIME_MARGIN_BYTES) <= budget }.getOrDefault(false)
    }

    /** Names the smallest case: even streamed weights leave the KV cache and the margin without enough free RAM. */
    private fun refusal(descriptor: ModelDescriptor, cache: KvCacheMode, available: Long, streamed: Boolean, released: Long): IllegalStateException {
        val need = descriptor.kvBytes(AutomaticLimits.MINIMUM_CONTEXT, cache)?.let { kv ->
            val weights = if (streamed) StreamLayout.charge(descriptor.streamLayout) ?: return@let null else 0L
            runCatching { Math.addExact(Math.addExact(weights, kv), RuntimeLimits.RUNTIME_MARGIN_BYTES) }.getOrNull()
        }
        val needText = need?.let { "about ${it shr 20} MiB" } ?: "an amount the model metadata does not give"
        val layoutHint = if (streamed && descriptor.streamLayout == null) " The GGUF tensor table gives no streamable layout " +
            "(an unsupported tensor type or no transformer blocks), so the streamed weights cannot be sized." else ""
        val mode = if (streamed) "even with streamed weights" else "with resident weights"
        val freed = if (released > 0) " plus about ${released shr 20} MiB released by unloading the current model" else ""
        return IllegalStateException("Not enough free RAM to load ${descriptor.name} $mode: ${available shr 20} MiB free$freed, " +
            "and the smallest context needs $needText.$layoutHint Close other apps or choose a smaller model.")
    }
}
