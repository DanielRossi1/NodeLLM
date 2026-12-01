package nodellm.core

/** One llama buffer type with the bytes llama_get_memory_breakdown reports for it (model, KV/context, compute). */
data class BufferBytes(val type: String, val model: Long, val context: Long, val compute: Long)

/** What was requested for the loaded context. [repack] is false when extra buffer types (CPU_REPACK) are disabled. */
data class LoadedRuntime(val streaming: Boolean, val repack: Boolean, val batch: Int, val microBatch: Int, val contextSize: Int,
                         /** Resident weights read into anonymous memory (llama use_mmap off); the CPU buffer is then not file-mapped. */
                         val weightsInRam: Boolean = false)

/**
 * Master-only diagnostic of the last successful load: which buffers hold the weights and how they are backed.
 * The llama breakdown is primary; it exists only once a context exists (F16 contexts are created on first use), so
 * the "model buffer size" log lines are the fallback and the cross-check. Pure; host-tested.
 */
object RuntimeLoadSummary {
    /** The buffer type of the repacked weights; its memory is anonymous RAM, never file-backed. */
    const val REPACK_TYPE = "CPU_REPACK"
    const val DEFAULT_CPU_TYPE = "CPU"
    /** Newest retained lines shown to the master; the native ring keeps more for logcat-style inspection. */
    const val LOG_TAIL = 40

    /** Rows are "name<TAB>model<TAB>context<TAB>compute" (see native/engine-memory.cpp); malformed rows are ignored. */
    fun parseBreakdown(rows: List<String>): List<BufferBytes> = rows.mapNotNull { row ->
        val fields = row.split('\t')
        val model = fields.getOrNull(1)?.toLongOrNull(); val context = fields.getOrNull(2)?.toLongOrNull()
        val compute = fields.getOrNull(3)?.toLongOrNull()
        if (fields.size != 4 || model == null || context == null || compute == null) null else BufferBytes(fields[0], model, context, compute)
    }

    fun residency(type: String, streaming: Boolean, weightsInRam: Boolean = false): String = when {
        type == REPACK_TYPE -> "anonymous"
        type == DEFAULT_CPU_TYPE && weightsInRam -> "anonymous"
        type == DEFAULT_CPU_TYPE && streaming -> "file-mapped"
        type == DEFAULT_CPU_TYPE -> "default-cpu"
        else -> "other"
    }

    /** [variant] is the scored CPU backend variant (CpuBackend.report); [logLines] are the retained llama/ggml lines. */
    fun build(variant: String?, loaded: LoadedRuntime, breakdown: List<BufferBytes>, logLines: List<String>): Map<String, Any?> {
        val logBuffers = LoadLogParser.bufferMiB(logLines)
        val fromBreakdown = breakdown.isNotEmpty()
        val buffers = if (fromBreakdown) breakdown else logBuffers.map { (type, mib) -> BufferBytes(type, (mib * 1024 * 1024).toLong(), 0, 0) }
        val weights = buffers.filter { it.model > 0 }.map { buffer ->
            mapOf("type" to buffer.type, "modelBytes" to buffer.model, "residency" to residency(buffer.type, loaded.streaming, loaded.weightsInRam)) }
        fun bytesWith(state: String): Long = weights.filter { it["residency"] == state }.sumOf { it["modelBytes"] as Long }
        return mapOf(
            "cpuVariant" to variant,
            "loadMode" to when { loaded.streaming -> "MMAP"; loaded.weightsInRam -> "NONE"; else -> "AUTO" },
            "weightsInRam" to loaded.weightsInRam,
            "mmapFallbackWarnings" to LoadLogParser.mmapFallbacks(logLines),
            "streaming" to loaded.streaming,
            "repack" to loaded.repack,
            "contextSize" to loaded.contextSize,
            "batch" to loaded.batch,
            "microBatch" to loaded.microBatch,
            "breakdownSource" to if (fromBreakdown) "llama-api" else "log-lines",
            "weightBuffers" to weights,
            "anonymousWeightBytes" to bytesWith("anonymous"),
            "fileMappedWeightBytes" to bytesWith("file-mapped"),
            "kvBytes" to breakdown.sumOf { it.context },
            "computeBytes" to breakdown.sumOf { it.compute },
            "logBufferMiB" to logBuffers,
            "logLines" to logLines.size,
            "logTail" to logLines.takeLast(LOG_TAIL))
    }
}
