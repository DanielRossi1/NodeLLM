package nodellm.core

/**
 * Chooses how a load runs from the RAM measured right before it: resident when the estimate fits the resident budget
 * ([ResidentBudget], the same rule the UI verdicts use), streamed when only streaming fits the measured free RAM, and a
 * refusal with the numbers when neither does. A resident load the estimate rejects is never attempted, and a load whose
 * KV layout is unknown is resident only when its weights alone fit the resident budget; streaming needs a known layout.
 */
object LoadPlanner {
    /** [maximumTokens] is null for manual presets, which keep their own output limit. [notice] explains a streamed load. */
    data class Plan(val context: Int, val streamed: Boolean, val maximumTokens: Int?, val notice: String?) {
        fun withNotice(extra: String?): Plan = if (extra == null) this else copy(notice = listOfNotNull(notice, extra).joinToString(" "))
    }

    /** Context from which a resident plan is kept even when streaming would allow more: storage-bound decoding costs more than the extra window. */
    const val RESIDENT_ENOUGH = RuntimeLimits.LEGACY_CONTEXT

    const val STREAMED_NOTICE = "The model needs more RAM than is free when resident, so its weights are streamed from storage. Responses are slower."

    /** [totalBytes] is the device's total RAM; it bounds the resident budget (see [ResidentBudget]). [fixedPromptTokens] is the node's own
     *  instructions (system prompt, tools, skills) counted in the window; a manual window too small for them gets a notice. */
    fun plan(descriptor: ModelDescriptor, cache: KvCacheMode, availableBytes: Long, totalBytes: Long, loaded: AutomaticLimits.Loaded?,
             automatic: Boolean, requestedContext: Int, streamingRequested: Boolean, fixedPromptTokens: Int = 0): Plan =
        plan(descriptor, KvFormat.symmetric(cache), availableBytes, totalBytes, loaded, automatic, requestedContext, streamingRequested, fixedPromptTokens)

    /** Same plan for an asymmetric K/V [format]: the RAM check counts both halves of the cache. */
    fun plan(descriptor: ModelDescriptor, cache: KvFormat, availableBytes: Long, totalBytes: Long, loaded: AutomaticLimits.Loaded?,
             automatic: Boolean, requestedContext: Int, streamingRequested: Boolean, fixedPromptTokens: Int = 0): Plan {
        require(fixedPromptTokens >= 0)
        val credit = loaded?.releasedBytes ?: 0L
        if (automatic) return automaticPlan(descriptor, cache, availableBytes, totalBytes, loaded, streamingRequested, fixedPromptTokens)
        return manualPlan(descriptor, cache, availableBytes, totalBytes, credit, requestedContext, streamingRequested, fixedPromptTokens).withNotice(belowInstructions(requestedContext, fixedPromptTokens))
    }

    /**
     * Automatic: the largest context the model's trained length and the RAM allow. Resident weights are kept while they reach
     * the ceiling; when they do not, the weights are streamed if that gives a larger context, because shrinking the context
     * only to stay resident is not what automatic mode is for. Streaming a dense model reads its weights from storage for every
     * token, so a resident plan that already reaches [RESIDENT_ENOUGH] tokens is kept (docs/automatic-limits.md). A model whose tensor layout cannot be streamed stays resident.
     */
    private fun automaticPlan(descriptor: ModelDescriptor, cache: KvFormat, available: Long, total: Long, loaded: AutomaticLimits.Loaded?,
                              streamingRequested: Boolean, fixed: Int): Plan {
        if (AutomaticLimits.instructionsNeed(fixed) > AutomaticLimits.ceiling(descriptor)) throw instructionsRefusal(descriptor, fixed)
        val released = loaded?.releasedBytes ?: 0L
        val floor = AutomaticLimits.minimumContext(fixed)
        val limits = AutomaticLimits.compute(descriptor, cache, available, loaded, streamed = streamingRequested, totalBytes = total, fixedPromptTokens = fixed)
        if (limits.fits == null) return unknownLayoutPlan(descriptor, available, total, loaded, limits, streamingRequested)
        if (streamingRequested) {
            if (limits.fits != true) throw refusal(descriptor, cache, available, released, floor, fixed)
            return Plan(limits.contextSize, true, limits.maximumTokens, null)
        }
        val streamed = AutomaticLimits.compute(descriptor, cache, available, loaded, streamed = true, fixedPromptTokens = fixed).takeIf { it.fits == true }
        val residentFits = limits.fits == true
        if (residentFits && (streamed == null || streamed.contextSize <= limits.contextSize || limits.contextSize >= RESIDENT_ENOUGH)) return Plan(limits.contextSize, false, limits.maximumTokens, null)
        if (streamed == null) throw refusal(descriptor, cache, available, released, floor, fixed)
        return Plan(streamed.contextSize, true, streamed.maximumTokens, STREAMED_NOTICE)
    }

    /** Names the instructions the model's own window cannot hold: the fix is a model with a longer window or a shorter system prompt. */
    private fun instructionsRefusal(descriptor: ModelDescriptor, fixed: Int): IllegalStateException {
        val window = AutomaticLimits.ceiling(descriptor)
        return IllegalStateException("${descriptor.name ?: "This model"} has a window of $window tokens, but the node instructions take about $fixed tokens " +
            "and a useful answer needs ${AutomaticLimits.instructionsNeed(fixed)} in total. Choose a model with a longer context or shorten the system prompt.")
    }

    /** A manual window below the room the fixed prompt, a useful answer and one short message need; null when the window is enough or unknown. */
    private fun belowInstructions(context: Int, fixed: Int): String? {
        if (fixed <= 0 || context >= AutomaticLimits.instructionsNeed(fixed)) return null
        return "The window of $context tokens is below the ${AutomaticLimits.instructionsNeed(fixed)} tokens that the node instructions (about $fixed) " +
            "and a useful answer need, so chat answers may be refused or cut short. Raise the context in the model settings."
    }

    /**
     * Resident-only plan, for a model that needs its weights in RAM (a vision model with its projector charged in [descriptor]): the requested
     * window when it fits, otherwise the largest window that does (at least [AutomaticLimits.minimumContext]), so the projector is reserved
     * when the context is chosen. Null when no window fits resident. A reduced manual window keeps its answer limit within half of it.
     */
    fun residentPlan(descriptor: ModelDescriptor, cache: KvFormat, availableBytes: Long, totalBytes: Long, loaded: AutomaticLimits.Loaded?,
                     automatic: Boolean, requestedContext: Int, fixedPromptTokens: Int = 0): Plan? {
        val limits = AutomaticLimits.compute(descriptor, cache, availableBytes, loaded, streamed = false, totalBytes = totalBytes, fixedPromptTokens = fixedPromptTokens)
        if (limits.fits != true) return null
        if (automatic) return Plan(limits.contextSize, false, limits.maximumTokens, null)
        val fits = runCatching { ModelMemory.estimate(descriptor, requestedContext, availableBytes, true, cache, credit = loaded?.releasedBytes ?: 0L, totalBytes = totalBytes).fit == "LIKELY_FITS" }
        return if (fits.getOrDefault(false)) Plan(requestedContext, false, null, null) else Plan(minOf(limits.contextSize, requestedContext), false, limits.maximumTokens, null)
    }

    /** Without a KV layout the RAM need is unknown: resident only when the weights and margin fit, never streamed. */
    private fun unknownLayoutPlan(descriptor: ModelDescriptor, available: Long, total: Long, loaded: AutomaticLimits.Loaded?,
                                  limits: AutomaticLimits.Limits, streamingRequested: Boolean): Plan {
        val credit = loaded?.releasedBytes ?: 0L
        val weights = loaded?.chargedWeights(descriptor) ?: descriptor.bytes
        if (!streamingRequested && residentWithinBounds(weights, available, total, credit, ComputeBuffer.bytes(descriptor, AutomaticLimits.MINIMUM_CONTEXT, WeightPlacement.RESIDENT))) return Plan(limits.contextSize, false, limits.maximumTokens, null)
        throw IllegalStateException("Cannot check the RAM for ${descriptor.name ?: "this model"}: its KV cache layout " +
            "(architecture ${descriptor.architecture ?: "unknown"}) is not supported by the memory estimate, and the weights, " +
            "${descriptor.bytes shr 20} MiB, do not fit resident RAM (${ResidentBudget.bytes(available, total) shr 20} MiB budget). " +
            "Choose a smaller model or one of a supported architecture.")
    }

    private fun manualPlan(descriptor: ModelDescriptor, cache: KvFormat, available: Long, total: Long, credit: Long, requested: Int,
                           streamingRequested: Boolean, fixed: Int): Plan {
        if (!streamingRequested) {
            val resident = ModelMemory.estimate(descriptor, requested, available, true, cache, credit = credit, totalBytes = total)
            if (resident.fit == "LIKELY_FITS") return Plan(requested, false, null, null)
            if (resident.fit == "UNKNOWN" && residentWithinBounds(descriptor.bytes, available, total, credit, ComputeBuffer.bytes(descriptor, requested, WeightPlacement.RESIDENT))) return Plan(requested, false, null, null)
        }
        val streamed = ModelMemory.estimate(descriptor, requested, available, true, cache, streamed = true, credit = credit)
        if (streamed.fit != "FITS_WITH_STREAMING") throw refusal(descriptor, cache, available, credit, requested, fixed)
        return Plan(requested, true, null, if (streamingRequested) null else STREAMED_NOTICE)
    }

    /** Weights plus the runtime margin within the resident budget, plus what the loaded instance releases. */
    private fun residentWithinBounds(weights: Long, available: Long, total: Long, credit: Long, compute: Long): Boolean {
        val budget = ResidentBudget.bytes(available, total, credit)
        return runCatching { Math.addExact(weights, compute) <= budget }.getOrDefault(false)
    }

    /**
     * Names the window that was refused and the free RAM the streamed plan would need for it, from the same rule that refused it
     * ([MemoryNeed.freeNeeded]); the figure is printed only when it exceeds the free RAM, so the message never contradicts itself.
     */
    private fun refusal(descriptor: ModelDescriptor, cache: KvFormat, available: Long, released: Long, context: Int, fixed: Int): IllegalStateException {
        val free = Math.addExact(available, released)
        val need = MemoryNeed.freeNeeded(descriptor, context, cache)?.takeIf { it > free }
        val needText = need?.let { "about ${(it + (1L shl 20) - 1) shr 20} MiB free" } ?: "more free RAM than the model metadata allows to size"
        val layoutHint = if (descriptor.streamLayout == null) " The GGUF tensor table gives no streamable layout " +
            "(an unsupported tensor type or no transformer blocks), so the streamed weights cannot be sized." else ""
        val freed = if (released > 0) " plus about ${released shr 20} MiB released by unloading the current model" else ""
        val instructions = if (fixed > 0) " The node instructions take about $fixed of those tokens." else ""
        val action = if (fixed > 0) "Close other apps, shorten the system prompt or choose a smaller model." else "Close other apps, choose a smaller context or a smaller model."
        return IllegalStateException("Not enough free RAM to load ${descriptor.name} even with streamed weights: ${available shr 20} MiB free$freed, " +
            "and a context of $context tokens needs $needText.$instructions$layoutHint $action")
    }
}
