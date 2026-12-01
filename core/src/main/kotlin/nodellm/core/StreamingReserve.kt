package nodellm.core

/**
 * RAM that streamed weights must leave free besides the resident weights: the KV cache of the context that will be
 * loaded plus the compute allowance (RuntimeLimits.RUNTIME_MARGIN_BYTES, the same constant ModelMemory uses).
 * The native loader subtracts this from MemAvailable before it plans the resident prefix and the ring.
 */
object StreamingReserve {
    /** Sent to the native loader when the KV size is unknown: streaming is then refused rather than guessed. */
    const val UNKNOWN = -1L

    /** KV bytes of the context that will really be allocated ([contextSize] capped by the model's trained length). */
    fun nativeBytes(descriptor: ModelDescriptor, contextSize: Int, cache: KvCacheMode): Long {
        val context = descriptor.contextLength?.let { minOf(it, contextSize.toLong()).toInt() } ?: contextSize
        val kv = descriptor.kvBytes(context, cache) ?: return UNKNOWN
        return runCatching { Math.addExact(kv, RuntimeLimits.RUNTIME_MARGIN_BYTES) }.getOrDefault(UNKNOWN)
    }
}
