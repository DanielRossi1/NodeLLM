package nodellm.core

/**
 * The one rule for the RAM a load needs, shared by the UI verdicts ([ModelMemory]), the context slider ([ContextChoice]),
 * [AutomaticLimits], [LoadPlanner] and the reserve sent to the native loader ([StreamingReserve]). A requirement is compared
 * with a budget: the resident budget for [WeightPlacement.RESIDENT], the measured free RAM (plus any credit) otherwise.
 *  - RESIDENT: weights + KV + compute buffer (micro-batch 256).
 *  - MAPPED: a dense model left to the page cache. Only the anonymous parts are charged in full (KV of the working window, compute
 *    buffer at micro-batch 512), plus the weights minus [PageCachePlan.CREDIT_BYTES], exactly the loader's test
 *    `weights <= MemAvailable - reserve + credit`. A mixture's non-expert tensors count as anonymous (expert mapping).
 *  - RING: resident prefix + ring + the loader's 1 GiB margin, KV of the whole context and the compute buffer of the ring micro-batch.
 */
object MemoryNeed {
    data class Need(val placement: WeightPlacement, val requiredBytes: Long, val weightsBytes: Long, val kvBytes: Long, val computeBytes: Long)

    private fun sum(vararg parts: Long): Long = parts.fold(0L) { total, part -> Math.addExact(total, part) }

    /** KV the loader reserves for a streamed load: a dense model's cache is lazily committed, so only the working window counts; mixtures reserve it all. */
    fun reservedKv(descriptor: ModelDescriptor, context: Int, format: KvFormat, placement: WeightPlacement): Long? {
        val dense = descriptor.streamLayout?.mixture == false
        return kv(descriptor, if (dense) minOf(context, StreamingReserve.WORKING_WINDOW) else context, format, placement)
    }

    /** KV of [context] tokens at the micro-batch the loader uses for [placement] (BatchPlanning: 256 resident, 512 mapped, the ring's own choice). */
    private fun kv(descriptor: ModelDescriptor, context: Int, format: KvFormat, placement: WeightPlacement): Long? =
        descriptor.kvBytes(context, format, ComputeBuffer.microBatch(descriptor, placement, context, flash(format)))

    /** MemAvailable moves by about 100 MiB between the preview and the load (and between Kotlin's reading and the loader's). Every streamed need
     *  and the reserve sent to the loader include this much, so a window the slider offers is not flipped to a refusal or to the ring by that jitter. */
    const val STREAM_SLACK_BYTES = 128L shl 20

    fun flash(format: KvFormat): Boolean = format.flashRequired

    fun resident(descriptor: ModelDescriptor, context: Int, format: KvFormat, weights: Long): Need? =
        kv(descriptor, context, format, WeightPlacement.RESIDENT)?.let { kv ->
            val compute = ComputeBuffer.bytes(descriptor, context, WeightPlacement.RESIDENT, flash(format))
            Need(WeightPlacement.RESIDENT, runCatching { sum(weights, kv, compute) }.getOrDefault(Long.MAX_VALUE), weights, kv, compute)
        }

    /** The reserve the loader subtracts from MemAvailable for the placement it will take: reserved KV, the compute buffer and [STREAM_SLACK_BYTES]. */
    fun reserve(descriptor: ModelDescriptor, context: Int, format: KvFormat, placement: WeightPlacement): Long? =
        reservedKv(descriptor, context, format, placement)?.let { kv -> sum(kv, ComputeBuffer.bytes(descriptor, context, placement, flash(format)), STREAM_SLACK_BYTES) }

    /**
     * Streamed load of [descriptor] against [freeBytes] (measured free RAM plus credit): the placement the loader will pick and what
     * it needs. Null when the tensor table or the KV layout is unknown.
     */
    fun streamed(descriptor: ModelDescriptor, context: Int, format: KvFormat, freeBytes: Long): Need? =
        mapped(descriptor, context, format, freeBytes) ?: unmapped(descriptor, context, format)

    /** The page-cache mapping, when the loader's own test ([PageCachePlan]) takes it for this window; its test only gets stricter as the context grows. */
    fun mapped(descriptor: ModelDescriptor, context: Int, format: KvFormat, freeBytes: Long): Need? {
        val layout = descriptor.streamLayout ?: return null
        val kvFull = kv(descriptor, context, format, WeightPlacement.MAPPED) ?: return null
        val reserve = reserve(descriptor, context, format, WeightPlacement.MAPPED) ?: return null
        if (PageCachePlan.forLayout(layout, PageCachePlan.room(freeBytes, reserve), layout.repeatsBlocks)?.pageCache != true) return null
        val compute = ComputeBuffer.bytes(descriptor, context, WeightPlacement.MAPPED, flash(format))
        // A looped graph is mapped whatever the free RAM (the loader skips its fit test): the weights are page cache, evictable, so only the anonymous
        // parts must fit (measured on the phone: Nanbeige at 4096 loads and generates with MemAvailable unchanged); a fit test only gates the prefetch.
        val cached = if (layout.repeatsBlocks && !layout.mixture) 0L else maxOf(0L, layout.tensorBytes - PageCachePlan.CREDIT_BYTES)
        return Need(WeightPlacement.MAPPED, sum(reserve, cached), layout.tensorBytes, kvFull, compute)
    }

    /** Expert mapping (mixtures) or the block ring, whatever the free RAM: the plan the loader falls back to when it does not map the file. */
    fun unmapped(descriptor: ModelDescriptor, context: Int, format: KvFormat): Need? {
        val layout = descriptor.streamLayout ?: return null
        val placement = if (layout.mixture) WeightPlacement.MAPPED else WeightPlacement.RING   // expert mapping keeps micro-batch 512
        val kvFull = kv(descriptor, context, format, placement) ?: return null
        val weights = StreamLayout.charge(layout) ?: return null
        val compute = ComputeBuffer.bytes(descriptor, context, placement, flash(format))
        return Need(placement, sum(weights, kvFull, compute, STREAM_SLACK_BYTES), weights, kvFull, compute)
    }

    /** Least free RAM (in bytes, credit included) at which the streamed plan of [context] is accepted by [MemoryVerdict]; null when no amount helps. */
    fun freeNeeded(descriptor: ModelDescriptor, context: Int, format: KvFormat): Long? {
        fun accepted(free: Long) = streamed(descriptor, context, format, free)?.let { MemoryVerdict.fits(it, MemoryVerdict.Budgets(free, free)) } == true
        var high = 1L shl 40
        if (!accepted(high)) return null
        var low = 0L
        while (low < high) { val mid = (low + high) ushr 1; if (accepted(mid)) high = mid else low = mid + 1 }
        return low
    }

    /** True when the load keeps the anonymous KV and compute buffers within [freeBytes]: the weights may then be evicted, but the process is never killed for them. */
    fun anonymousFits(need: Need, freeBytes: Long): Boolean = need.placement != WeightPlacement.MAPPED ||
        runCatching { sum(need.kvBytes, need.computeBytes, PROCESS_BASE_BYTES) <= freeBytes }.getOrDefault(false)

    /** Anonymous memory of an idle process (runtime, JVM, buffers): measured 70-100 MiB before any load. */
    const val PROCESS_BASE_BYTES = 128L shl 20
}
