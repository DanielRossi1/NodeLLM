package nodellm.core

/**
 * RAM that streamed weights must leave free besides the resident weights: the KV cache of the context that will be
 * loaded plus the compute allowance (RuntimeLimits.RUNTIME_MARGIN_BYTES, the same constant ModelMemory uses).
 * The native loader subtracts this from MemAvailable before it plans the resident prefix and the ring.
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
    fun nativeBytes(descriptor: ModelDescriptor, contextSize: Int, cache: KvCacheMode): Long {
        val allocated = descriptor.contextLength?.let { minOf(it, contextSize.toLong()).toInt() } ?: contextSize
        val context = if (descriptor.streamLayout?.mixture == false) minOf(allocated, WORKING_WINDOW) else allocated
        val kv = descriptor.kvBytes(context, cache) ?: return UNKNOWN
        return runCatching { Math.addExact(kv, RuntimeLimits.RUNTIME_MARGIN_BYTES) }.getOrDefault(UNKNOWN)
    }
}
