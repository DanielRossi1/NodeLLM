package nodellm.core

/**
 * Context and output computed from free RAM each time a model loads, for presets in automatic mode.
 * Estimate only: the result is the largest context whose KV cache (and the weights, when the model is
 * not already resident) and the compute buffer ([ComputeBuffer]) fit in free memory; it is not a peak guarantee.
 * With [streamed] the weights are read from storage: the placement the loader takes (mapped or ring, [MemoryNeed.streamed]) decides what counts.
 * [totalBytes] (device total RAM) widens only the resident budget; see [ResidentBudget].
 */
object AutomaticLimits {
    const val MINIMUM_CONTEXT = 2048
    /** Automatic contexts are multiples of this step: the largest one whose RAM need fits is chosen (see [largestFitting]). */
    const val CONTEXT_STEP = 1024

    /** Highest context automatic mode may choose for the model: its trained length, within the engine ceiling and the automatic cap. */
    fun ceiling(descriptor: ModelDescriptor): Int =
        minOf(RuntimeLimits.MAX_CONTEXT.toLong(), descriptor.contextLength ?: RuntimeLimits.MAX_CONTEXT.toLong(), RuntimeLimits.AUTOMATIC_CONTEXT_CAP.toLong()).toInt()

    /** Largest multiple of [CONTEXT_STEP] in [minimum]..[ceiling] (or [ceiling] itself) that [fits]. The accepted set can have a gap
     *  (mapped, then ring), so the search starts at [top] (the exact largest window) and steps down to the first window that fits. */
    private fun largestFitting(minimum: Int, ceiling: Int, top: Int, fits: (Int) -> Boolean?): Int {
        if (fits(ceiling) == true) return ceiling
        var value = minOf(top, ceiling - 1) / CONTEXT_STEP * CONTEXT_STEP
        while (value > minimum && fits(value) != true) value -= CONTEXT_STEP
        return maxOf(minimum, value)
    }

    /** The loaded engine. [ModelSwap] releases it before the new load: its resident KV is credited, and a reload of
     *  the same model is charged its weights once (released, then read again). F16 KV becomes resident on first use.
     *  [weightsBytes] are the weights it holds in RAM (0 when streamed, flagged by [streamed]: a streamed engine's
     *  weights are not resident and are charged again on reload); another model's load releases them too. */
    data class Loaded(val sameModel: Boolean, val kvBytes: Long, val cacheResident: Boolean, val weightsBytes: Long = 0L, val streamed: Boolean = false) {
        /** RAM the release frees before a load: the written KV and the weights it holds (a reload releases them too and reads them again,
         *  see [chargedWeights]); this is exactly what the plan made after the release finds as extra free RAM. */
        val releasedBytes: Long get() = (if (cacheResident) kvBytes else 0L) + weightsBytes

        /** Weights the next load charges: a model whose weights are held (credited above) is charged them again whether it is the same or another one;
         *  only a same-model record that reports no held weights counts them as already resident. */
        fun chargedWeights(descriptor: ModelDescriptor): Long = if (sameModel && weightsBytes == 0L && !streamed) 0L else descriptor.bytes

        companion object {
            /** KV the release really frees: the KV buffers are lazily committed, so only [residentBytes] (the written cells) go back to the OS;
             *  crediting the whole [bufferBytes] of a 32K window promised ~1.4 GiB that a release never returned. Unknown residency keeps the buffer. */
            fun releasableKv(bufferBytes: Long?, residentBytes: Long?): Long = (bufferBytes ?: 0L).let { buffer -> residentBytes?.coerceIn(0L, buffer) ?: buffer }
        }
    }

    /** [fits] is false when even the minimum context does not fit, null when the KV layout is unknown. */
    data class Limits(val contextSize: Int, val maximumTokens: Int, val freeBytes: Long, val kvBytes: Long?,
                      val ramLimited: Boolean, val fits: Boolean? = null, val streamed: Boolean = false)

    /**
     * The minimum context needs only the margin. Above it the largest of [CANDIDATES] (and the model's own limit) that
     * fits the same budget is chosen: weights (when charged), KV and the margin must fit within [free].
     */
    fun compute(descriptor: ModelDescriptor, cache: KvCacheMode, availableBytes: Long, loaded: Loaded?, streamed: Boolean = false,
                totalBytes: Long? = null): Limits = compute(descriptor, KvFormat.symmetric(cache), availableBytes, loaded, streamed, totalBytes)

    /** Same limits for an asymmetric K/V [format]. */
    fun compute(descriptor: ModelDescriptor, format: KvFormat, availableBytes: Long, loaded: Loaded?, streamed: Boolean = false,
                totalBytes: Long? = null): Limits {
        require(availableBytes >= 0)
        val modelCeiling = minOf(RuntimeLimits.MAX_CONTEXT.toLong(), descriptor.contextLength ?: RuntimeLimits.MAX_CONTEXT.toLong()).toInt()
        val ceiling = ceiling(descriptor)
        val credit = loaded?.releasedBytes ?: 0L
        // Resident loads plan against the resident budget (ResidentBudget); streamed loads keep the measured free RAM.
        val free = if (streamed) availableBytes + credit else ResidentBudget.bytes(availableBytes, totalBytes, credit)
        // One rule (MemoryNeed): resident weights, or the streamed plan (mapped or ring) the loader would take; unknown when the layout is.
        val budgets = MemoryVerdict.Budgets(free, free)
        val weights = loaded?.chargedWeights(descriptor) ?: descriptor.bytes
        fun fits(context: Int): Boolean? =
            (if (streamed) MemoryNeed.streamed(descriptor, context, format, free) else MemoryNeed.resident(descriptor, context, format, weights))
                ?.let { MemoryVerdict.fits(it, budgets) }
        // Unknown KV layout: keep the previous fixed ceiling rather than guess the memory.
        val minimum = minOf(ceiling, MINIMUM_CONTEXT)
        val minimumFits = fits(minimum)
        if (minimumFits == null) return limits(minOf(modelCeiling, RuntimeLimits.LEGACY_CONTEXT), free, null, false, null)
        // Nothing fits: the minimum is reported with fits=false so the caller refuses before any native allocation.
        if (!minimumFits) return limits(minimum, free, descriptor.kvBytes(minimum, format), true, false)
        val top = MemoryVerdict.largestContext(descriptor, ceiling, format, weights, !streamed, streamed, budgets)
        val chosen = largestFitting(minimum, ceiling, top, ::fits)
        return limits(chosen, free, descriptor.kvBytes(chosen, format), chosen < ceiling, true)
    }

    /** Half of the context for the answer (reasoning included), half for instructions, history and tools. */
    private fun limits(context: Int, free: Long, kv: Long?, ramLimited: Boolean, fits: Boolean?) =
        Limits(context, maxOf(1, context / 2), free, kv, ramLimited, fits)
}
