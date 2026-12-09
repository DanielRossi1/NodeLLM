package nodellm.core

/** One attention class of the KV cache: kv heads and head widths of its layers, as llama.cpp allocates them. */
data class KvClass(val kvHeads: Long, val keyDimensions: Long, val valueDimensions: Long?) {
    /** Bytes of one token position in one layer; a null value width means no V tensor (MLA caches only the latent key). */
    fun bytesPerCell(cache: KvCacheMode): Long = bytesPerCell(KvFormat.symmetric(cache))
    fun bytesPerCell(format: KvFormat): Long =
        format.cellBytes(Math.multiplyExact(kvHeads, keyDimensions), valueDimensions?.let { Math.multiplyExact(kvHeads, it) })
}

/**
 * llama.cpp cell allocation (pinned 8bb3cf0): n_ctx is padded to 256 whatever the flash setting (llama-context.cpp), with swa_full
 * off window layers keep window + the real n_ubatch cells, padded; recurrent state holds (1 + n_rs_seq) rows per sequence
 * (llama-memory-recurrent.cpp), the extra rows being the rollback snapshots of speculative drafts.
 */
object KvAllocation {
    private const val PAD = 256L
    fun bytes(context: Int, cache: KvCacheMode, full: KvClass, fullLayers: Long, window: KvClass, windowLayers: Long,
              windowSize: Long?, stateBytes: Long, microBatch: Int = RuntimeLimits.MICRO_BATCH,
              recurrentSnapshots: Int = RuntimeLimits.RECURRENT_SNAPSHOTS): Long =
        bytes(context, KvFormat.symmetric(cache), full, fullLayers, window, windowLayers, windowSize, stateBytes, microBatch, recurrentSnapshots)

    fun bytes(context: Int, format: KvFormat, full: KvClass, fullLayers: Long, window: KvClass, windowLayers: Long,
              windowSize: Long?, stateBytes: Long, microBatch: Int = RuntimeLimits.MICRO_BATCH,
              recurrentSnapshots: Int = RuntimeLimits.RECURRENT_SNAPSHOTS): Long {
        require(microBatch > 0 && recurrentSnapshots >= 0)
        val cells = (context.toLong() + PAD - 1) / PAD * PAD
        val windowCells = if (windowLayers == 0L) 0L
            else minOf(cells, (requireNotNull(windowSize) + microBatch + PAD - 1) / PAD * PAD)
        val fullBytes = Math.multiplyExact(Math.multiplyExact(cells, fullLayers), full.bytesPerCell(format))
        val windowBytes = Math.multiplyExact(Math.multiplyExact(windowCells, windowLayers), window.bytesPerCell(format))
        val state = Math.multiplyExact(stateBytes, 1L + recurrentSnapshots)
        return Math.addExact(Math.addExact(fullBytes, windowBytes), state)
    }
}
