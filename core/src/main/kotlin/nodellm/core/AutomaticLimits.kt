package nodellm.core

/**
 * Context and output computed from free RAM each time a model loads, for presets in automatic mode.
 * Estimate only: the result is the largest context whose KV cache (and the weights, when the model is
 * not already resident) fits in free memory minus [RuntimeLimits.RUNTIME_MARGIN_BYTES]; it is not a peak guarantee.
 * With [streamed] the weights are read from storage: only the native plan's weights need ([StreamLayout]), KV and the margin count.
 * [totalBytes] (device total RAM) widens only the resident budget; see [ResidentBudget].
 */
object AutomaticLimits {
    const val MINIMUM_CONTEXT = 2048
    /** Automatic contexts are multiples of this step: the largest one whose RAM need fits is chosen (see [largestFitting]). */
    const val CONTEXT_STEP = 1024

    /** Highest context automatic mode may choose for the model: its trained length, within the engine ceiling and the automatic cap. */
    fun ceiling(descriptor: ModelDescriptor): Int =
        minOf(RuntimeLimits.MAX_CONTEXT.toLong(), descriptor.contextLength ?: RuntimeLimits.MAX_CONTEXT.toLong(), RuntimeLimits.AUTOMATIC_CONTEXT_CAP.toLong()).toInt()

    /** Largest multiple of [CONTEXT_STEP] in [minimum]..[ceiling] (or [ceiling] itself) that [fits]; KV need grows with the context, so a binary search is exact. */
    private fun largestFitting(minimum: Int, ceiling: Int, fits: (Int) -> Boolean?): Int {
        if (fits(ceiling) == true) return ceiling
        var low = minimum / CONTEXT_STEP; var high = (ceiling - 1) / CONTEXT_STEP   // low fits (checked by the caller)
        while (low < high) { val mid = (low + high + 1) / 2; if (fits(mid * CONTEXT_STEP) == true) low = mid else high = mid - 1 }
        return maxOf(minimum, low * CONTEXT_STEP)
    }

    /** The loaded engine. [ModelSwap] releases it before the new load: its resident KV is credited, and a reload of
     *  the same model is charged its weights once (released, then read again). F16 KV becomes resident on first use.
     *  [weightsBytes] are the weights it holds in RAM (0 when streamed); another model's load releases them too. */
    data class Loaded(val sameModel: Boolean, val kvBytes: Long, val cacheResident: Boolean, val weightsBytes: Long = 0L) {
        /** RAM the release frees before a load: KV buffers, plus the weights when a different model replaces it. */
        val releasedBytes: Long get() = (if (cacheResident) kvBytes else 0L) + (if (sameModel) 0L else weightsBytes)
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
        val free = (if (streamed) availableBytes else ResidentBudget.bytes(availableBytes, totalBytes)) + credit
        // Streamed: the weights charge of the native plan (StreamLayout); unknown when the tensor table is not readable.
        val weights = when {
            streamed -> StreamLayout.charge(descriptor.streamLayout) ?: return limits(minOf(modelCeiling, RuntimeLimits.LEGACY_CONTEXT), free, null, false, null)
            loaded?.sameModel == true -> 0L
            else -> descriptor.bytes
        }
        fun fits(context: Int): Boolean? = descriptor.kvBytes(context, format)?.let { kv ->
            runCatching { Math.addExact(Math.addExact(weights, kv), RuntimeLimits.RUNTIME_MARGIN_BYTES) <= free }.getOrDefault(false)
        }
        // Unknown KV layout: keep the previous fixed ceiling rather than guess the memory.
        val minimum = minOf(ceiling, MINIMUM_CONTEXT)
        val minimumFits = fits(minimum)
        if (minimumFits == null) return limits(minOf(modelCeiling, RuntimeLimits.LEGACY_CONTEXT), free, null, false, null)
        // Nothing fits: the minimum is reported with fits=false so the caller refuses before any native allocation.
        if (!minimumFits) return limits(minimum, free, descriptor.kvBytes(minimum, format), true, false)
        val chosen = largestFitting(minimum, ceiling, ::fits)
        return limits(chosen, free, descriptor.kvBytes(chosen, format), chosen < ceiling, true)
    }

    /** Half of the context for the answer (reasoning included), half for instructions, history and tools. */
    private fun limits(context: Int, free: Long, kv: Long?, ramLimited: Boolean, fits: Boolean?) =
        Limits(context, maxOf(1, context / 2), free, kv, ramLimited, fits)
}
