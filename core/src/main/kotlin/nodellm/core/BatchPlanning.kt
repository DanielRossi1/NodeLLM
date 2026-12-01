package nodellm.core

/** Logical (n_batch) and physical (n_ubatch) prompt-batch sizes, fixed when the llama context is created. */
data class BatchSettings(val batch: Int, val microBatch: Int)

object BatchPlanning {
    const val MIN = 32
    const val MAX = 2048
    /** Automatic values match the sizes used before these settings existed: 512 with streaming, 256 otherwise. */
    const val AUTOMATIC_RESIDENT = 256
    const val AUTOMATIC_STREAMING = 512

    /** 0 means automatic for either field; the physical batch defaults to the logical one. Rejects out-of-range or inverted sizes. */
    fun resolve(batchSize: Int, microBatchSize: Int, streaming: Boolean): BatchSettings {
        require(batchSize == 0 || batchSize in MIN..MAX) { "Batch size must be automatic (0) or between $MIN and $MAX" }
        require(microBatchSize == 0 || microBatchSize in MIN..MAX) { "Micro-batch size must be automatic (0) or between $MIN and $MAX" }
        val batch = if (batchSize != 0) batchSize else if (streaming) AUTOMATIC_STREAMING else AUTOMATIC_RESIDENT
        val micro = if (microBatchSize != 0) microBatchSize else batch
        require(micro <= batch) { "Micro-batch size ($micro) must not exceed the batch size ($batch)" }
        return BatchSettings(batch, micro)
    }
}
