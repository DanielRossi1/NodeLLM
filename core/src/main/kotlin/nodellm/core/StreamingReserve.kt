package nodellm.core

/**
 * RAM that streamed weights must leave free besides the weights: the KV cache of the context that will be loaded plus the
 * compute buffer ([ComputeBuffer], estimated from the metadata and the micro-batch of the placement the loader will take).
 * The native loader subtracts this from MemAvailable before it plans the page-cache mapping, the resident prefix and the ring.
 * The KV buffers are lazily committed (only touched pages cost RAM), so a dense model reserves the KV of at most
 * [WORKING_WINDOW] tokens: reserving a 32K window up front pushed a 1.5 GB model from the page cache onto the block ring
 * (1 token/s measured) although a chat touches a few thousand positions. Mixtures keep the full reserve.
 */
object StreamingReserve {
    /** Sent to the native loader when the KV size is unknown: streaming is then refused rather than guessed. */
    const val UNKNOWN = -1L

    /** Positions a dense model reserves KV for; a longer conversation commits more pages and the kernel evicts file-backed weights first. */
    const val WORKING_WINDOW = RuntimeLimits.LEGACY_CONTEXT

    /** KV bytes of the context that will really be allocated ([contextSize] capped by the model's trained length). */
    fun allocated(descriptor: ModelDescriptor, contextSize: Int): Int =
        descriptor.contextLength?.let { minOf(it, contextSize.toLong()).toInt() } ?: contextSize

    fun nativeBytes(descriptor: ModelDescriptor, contextSize: Int, cache: KvCacheMode): Long =
        nativeBytes(descriptor, contextSize, KvFormat.symmetric(cache), null)

    /**
     * Reserve for the placement the loader will take. With the measured [availableBytes] the page-cache test of
     * [PageCachePlan] picks the mapped reserve (micro-batch 512) when the weights fit, as the loader does with the same number;
     * without it, or when the weights do not fit, the larger ring reserve is sent. [UNKNOWN] when the KV layout is unknown.
     */
    fun nativeBytes(descriptor: ModelDescriptor, contextSize: Int, format: KvFormat, availableBytes: Long?): Long {
        val context = allocated(descriptor, contextSize)
        val ring = MemoryNeed.reserve(descriptor, context, format, WeightPlacement.RING) ?: return UNKNOWN
        val mapped = MemoryNeed.reserve(descriptor, context, format, WeightPlacement.MAPPED) ?: return UNKNOWN
        val layout = descriptor.streamLayout
        val usesMapping = layout != null && (layout.repeatsBlocks || layout.mixture || availableBytes != null &&
            PageCachePlan.forLayout(layout, PageCachePlan.room(availableBytes, mapped), false)?.pageCache == true)
        return if (usesMapping) mapped else ring
    }
}
