package nodellm.core

/**
 * GGUF weights + block/padding-aware KV; excludes measured resident RAM and switch peaks.
 * [streamed]: the weights are read from storage on demand (mmap, no lock), so they are not charged to RAM;
 * [estimatedBaseBytes] then holds the KV cache only and the verdict is FITS_WITH_STREAMING when KV + margin fit.
 * [ownCreditBytes]: memory the loaded instance itself already holds and releases on reload (weights and KV buffers).
 * Verdicts compare against [budgetBytes] = free RAM + that credit; [ramAvailableBytes] stays the measured free RAM.
 * A resident verdict uses the resident budget ([ResidentBudget]) when [totalRamBytes] is known; streamed verdicts never do.
 */
data class ModelMemory(val weightsBytes: Long, val kvBytes: Long?, val estimatedBaseBytes: Long?, val contextSize: Int,
                       val ramAvailableBytes: Long, val exceedsAvailable: Boolean?, val metadataVerified: Boolean,
                       val kvCache: KvCacheMode = KvCacheMode.F16, val maximumContextTokens: Int? = null,
                       val measuredWeights: Boolean = false,
                       val note: String = NEW_LOAD_NOTE,
                       val streamed: Boolean = false, val ownCreditBytes: Long = 0, val totalRamBytes: Long? = null,
                       /** Weights of the native streamed plan + KV + margin + headroom; null when the tensor table is unknown. */
                       val streamRequiredBytes: Long? = null,
                       /** V cache mode when it differs from [kvCache] (asymmetric master option); null when K and V are equal. */
                       val kvValueCache: KvCacheMode? = null) {
    val runtimeReserveBytes: Long get() = RuntimeLimits.RUNTIME_MARGIN_BYTES
    /** RAM a verdict may use: the measured free RAM when streamed, else the resident budget. */
    val ramBudgetBytes: Long get() = if (streamed) ramAvailableBytes else ResidentBudget.bytes(ramAvailableBytes, totalRamBytes)
    /** RAM budget plus what the loaded instance of this model holds; the bound every verdict uses. */
    val budgetBytes: Long get() = runCatching { Math.addExact(ramBudgetBytes, ownCreditBytes) }.getOrDefault(Long.MAX_VALUE)
    /** Budget of a streamed plan: the measured free RAM plus the credit, never the resident share (the native loader reads MemAvailable). */
    val streamBudgetBytes: Long get() = runCatching { Math.addExact(ramAvailableBytes, ownCreditBytes) }.getOrDefault(Long.MAX_VALUE)
    val estimatedRequiredBytes: Long? get() = estimatedBaseBytes?.let { runCatching { Math.addExact(it,runtimeReserveBytes) }.getOrNull() }
    /** Verdicts: FITS_WITH_STREAMING means the model fits only when its weights are streamed (slow, but usable). */
    val fit: String get() = when {
        streamed -> when {
            estimatedRequiredBytes == null -> "UNKNOWN"
            estimatedRequiredBytes!! > budgetBytes -> "INSUFFICIENT"
            else -> "FITS_WITH_STREAMING"
        }
        weightsBytes > budgetBytes -> if (streamRequiredBytes != null && streamRequiredBytes <= streamBudgetBytes) "FITS_WITH_STREAMING" else "INSUFFICIENT"
        exceedsAvailable == true -> "INSUFFICIENT"
        estimatedRequiredBytes == null -> "UNKNOWN"
        estimatedRequiredBytes!! > budgetBytes -> "INSUFFICIENT"
        else -> "LIKELY_FITS"
    }
    fun assessment(): Map<String,Any?> = mapOf("weightsBytes" to weightsBytes,"kvBytes" to kvBytes,
        "estimatedBaseBytes" to estimatedBaseBytes,"contextSize" to contextSize,"ramAvailableBytes" to ramAvailableBytes,
        "exceedsAvailable" to exceedsAvailable,"metadataVerified" to metadataVerified,"note" to note,
        "runtimeReserveBytes" to runtimeReserveBytes,"estimatedRequiredBytes" to estimatedRequiredBytes,"fit" to fit,
        "kvCache" to kvCache.name,"kvValueCache" to kvValueCache?.name,"maximumContextTokens" to maximumContextTokens,"measuredWeights" to measuredWeights,
        "streamed" to streamed,"ownCreditBytes" to ownCreditBytes,"budgetBytes" to budgetBytes,
        "totalRamBytes" to totalRamBytes,"ramBudgetBytes" to ramBudgetBytes)
    companion object {
        const val NEW_LOAD_NOTE = "New-load estimate. Runtime model buffers can exceed GGUF size. Current free RAM gives no credit for unloading the active model. Reserve is an allowance; buffer allocations are not resident RAM."
        const val RELOAD_NOTE = "Reload estimate for the loaded model: its own weights and KV buffers count as released before the new load. Runtime allowance is not a peak guarantee."
        const val SWITCH_NOTE = "Switch estimate: the loaded model is unloaded before this one loads, so its weights and KV buffers count as released. Runtime allowance is not a peak guarantee."
        /** [credit] is what the loaded instance of this same model releases on reload; the weights it charges are the observed ones. */
        fun estimate(descriptor: ModelDescriptor, requestedContext: Int, available: Long, verified: Boolean, cache: KvCacheMode = KvCacheMode.F16,
                     observedWeights: Long? = null, streamed: Boolean = false, credit: Long = 0L, totalBytes: Long? = null,
                     note: String? = null): ModelMemory =
            estimate(descriptor, requestedContext, available, verified, KvFormat.symmetric(cache), observedWeights, streamed, credit, totalBytes, note)

        /** Same estimate for an asymmetric K/V [format]; K and V bytes come from [ModelDescriptor.kvBytes] per format. */
        fun estimate(descriptor: ModelDescriptor, requestedContext: Int, available: Long, verified: Boolean, format: KvFormat,
                     observedWeights: Long? = null, streamed: Boolean = false, credit: Long = 0L, totalBytes: Long? = null,
                     note: String? = null): ModelMemory {
            require(requestedContext in 128..RuntimeLimits.MAX_CONTEXT && available >= 0 && credit >= 0)
            val ram = if (streamed) available else ResidentBudget.bytes(available, totalBytes)
            val budget = runCatching { Math.addExact(ram, credit) }.getOrDefault(Long.MAX_VALUE)
            val context = descriptor.contextLength?.let { minOf(it,requestedContext.toLong()).toInt() } ?: requestedContext
            // KV layout from metadata per architecture (KvShapeReader); null when unknown.
            val kv = verdictKv(descriptor,context,format)
            // Runtime tensor buffers can be smaller than the file (tokenizer/metadata are not tensors).
            val weights=observedWeights?.takeIf { it>0 } ?: descriptor.bytes
            // Streamed: the weights charge is the native plan's need (StreamLayout), null when the tensor table is unknown.
            val streamRequired = StreamLayout.charge(descriptor.streamLayout)?.let { c -> kv?.let { k -> runCatching { Math.addExact(Math.addExact(c, k), RuntimeLimits.RUNTIME_MARGIN_BYTES) }.getOrNull() } }
            // A resident request whose weights do not fit but whose streamed plan fits the measured free RAM gets the
            // FITS_WITH_STREAMING verdict (see fit). Its base and ceiling use the same streamed charge and free-RAM budget.
            val streamBudget = runCatching { Math.addExact(available, credit) }.getOrDefault(Long.MAX_VALUE)
            val streamFallback = !streamed && streamRequired != null && weights > budget && streamRequired <= streamBudget
            val charged: Long? = if (streamed || streamFallback) StreamLayout.charge(descriptor.streamLayout) else weights
            val searchBudget = if (streamed || streamFallback) streamBudget else budget
            val base = kv?.let { k -> charged?.let { c -> runCatching { Math.addExact(c, k) }.getOrNull() } }
            var low = 0; var high = minOf(RuntimeLimits.MAX_CONTEXT.toLong(),descriptor.contextLength ?: RuntimeLimits.MAX_CONTEXT.toLong()).toInt()
            while (low < high) {
                val mid = (low+high+1)/2
                val required = charged?.let { c -> verdictKv(descriptor,mid,format)?.let { runCatching { Math.addExact(Math.addExact(c,it),RuntimeLimits.RUNTIME_MARGIN_BYTES) }.getOrNull() } }
                if (required != null && required <= searchBudget) low=mid else high=mid-1
            }
            return ModelMemory(weights,kv,base,context,available,base?.let { it > searchBudget },verified,format.key,
                if (kv == null) null else low.takeIf { it >= 128 } ?: 0,observedWeights?.let { it>0 }==true,
                note = note ?: if (credit > 0) RELOAD_NOTE else NEW_LOAD_NOTE,
                streamed = streamed, ownCreditBytes = credit, totalRamBytes = if (streamed) null else totalBytes,
                streamRequiredBytes = streamRequired, kvValueCache = format.value.takeUnless { format.symmetric })
        }

        /**
         * Memory the loaded instance of a model holds and releases on reload: its weights (measured when the engine reports them,
         * else the GGUF size; none when streamed) plus its initialized KV buffers. Only the active loaded model holds anything.
         */
        fun heldByLoadedInstance(descriptor: ModelDescriptor, measuredWeights: Long?, streamed: Boolean, measuredKvBytes: Long): Long {
            require(measuredKvBytes >= 0)
            val weights = if (streamed) 0L else measuredWeights?.takeIf { it > 0 } ?: descriptor.bytes
            return runCatching { Math.addExact(weights, measuredKvBytes) }.getOrDefault(Long.MAX_VALUE)
        }

        /** Hybrid architectures whose UI memory verdict stays UNKNOWN. qwen35 is promoted (24 Nov): its layout is read from the
         *  header and the planner already used it; granitehybrid stays UNKNOWN until its layout is verified on a device. */
        private val UNPROMOTED_ARCHITECTURES = setOf("granitehybrid")

        /**
         * KV bytes behind the memory verdict. Hybrid layouts are not promoted here even when the metadata gives a
         * layout; legacy records do not keep the layout, so the architecture decides. AutomaticLimits reads the layout directly.
         */
        private fun verdictKv(descriptor: ModelDescriptor, context: Int, format: KvFormat): Long? =
            if (descriptor.architecture in UNPROMOTED_ARCHITECTURES) null else descriptor.kvBytes(context, format)

        /** Up to [RuntimeLimits.LEGACY_CONTEXT] as before; beyond it only with a known estimate that fits with a margin. */
        fun allowsContext(descriptor: ModelDescriptor, context: Int, available: Long, cache: KvCacheMode = KvCacheMode.F16): Boolean {
            if (context <= RuntimeLimits.LEGACY_CONTEXT) return true
            val base = estimate(descriptor, context, available, true,cache).estimatedBaseBytes ?: return false
            return runCatching { Math.addExact(base, RuntimeLimits.RUNTIME_MARGIN_BYTES) <= available }.getOrDefault(false)
        }
    }
}
