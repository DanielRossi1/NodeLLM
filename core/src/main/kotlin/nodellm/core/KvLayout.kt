package nodellm.core

/** One attention class of the KV cache: kv heads and head widths of its layers, as llama.cpp allocates them. */
data class KvClass(val kvHeads: Long, val keyDimensions: Long, val valueDimensions: Long?) {
    /** Bytes of one token position in one layer; a null value width means no V tensor (MLA caches only the latent key). */
    fun bytesPerCell(cache: KvCacheMode): Long = Math.addExact(
        cache.rowBytes(Math.multiplyExact(kvHeads, keyDimensions)),
        valueDimensions?.let { cache.rowBytes(Math.multiplyExact(kvHeads, it)) } ?: 0L)
}

/** llama.cpp cell allocation: n_ctx is padded to 256; with swa_full off, window layers keep window + ubatch cells, padded. */
object KvAllocation {
    private const val PAD = 256L
    fun bytes(context: Int, cache: KvCacheMode, full: KvClass, fullLayers: Long, window: KvClass, windowLayers: Long,
              windowSize: Long?, stateBytes: Long): Long {
        val cells = (context.toLong() + PAD - 1) / PAD * PAD
        val windowCells = if (windowLayers == 0L) 0L
            else minOf(cells, (requireNotNull(windowSize) + RuntimeLimits.MICRO_BATCH + PAD - 1) / PAD * PAD)
        val fullBytes = Math.multiplyExact(Math.multiplyExact(cells, fullLayers), full.bytesPerCell(cache))
        val windowBytes = Math.multiplyExact(Math.multiplyExact(windowCells, windowLayers), window.bytesPerCell(cache))
        return Math.addExact(Math.addExact(fullBytes, windowBytes), stateBytes)
    }
}
