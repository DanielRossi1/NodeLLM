package nodellm.core

/**
 * Estimate of llama.cpp's compute buffer (the scheduler's graph reservation, committed in full after the first decode) from GGUF
 * metadata, replacing the flat 512 MiB of earlier versions. Measured on the phone (CPU, F16 KV, flash attention off, 16 loads in
 * build/x10/ram-audit/, table in docs/automatic-limits.md):
 *   scores  = 4 * microBatch * (heads + 1) * paddedContext      (f32 KQ scores of one layer plus the mask; exact on all points)
 *   base    = microBatch * 40 * embedding + 24 * vocabulary     (activations of one micro-batch; envelope of 4.7..9.5 floats/embedding)
 *   compute = max(FLOOR, 1.10 * (scores + base) + FIXED)
 * The scores term is charged even with flash attention (which needs less): the estimate never undercuts a measured value.
 * Metadata that does not give heads or embedding keeps the old flat [RuntimeLimits.RUNTIME_MARGIN_BYTES].
 */
object ComputeBuffer {
    private const val CONTEXT_PAD = 256L
    private const val BASE_BYTES_PER_EMBEDDING = 40L
    private const val LOGIT_BYTES_PER_TOKEN = 24L
    private const val FIXED_BYTES = 8L shl 20
    /** Smallest estimate: the 135M model measured 24 MiB at 2048 tokens. */
    const val FLOOR_BYTES = 32L shl 20
    /** Safety factor over the fitted curve, in percent. */
    private const val SAFETY_PERCENT = 110L

    /** Compute buffer of a model with the given shape at [context] tokens and [microBatch] tokens per micro-batch. */
    fun bytes(heads: Long, embedding: Long, vocabulary: Long, context: Int, microBatch: Int): Long {
        require(heads > 0 && embedding > 0 && vocabulary >= 0 && context > 0 && microBatch > 0)
        val padded = (context.toLong() + CONTEXT_PAD - 1) / CONTEXT_PAD * CONTEXT_PAD
        // Exact arithmetic: overflowing metadata must saturate to a fail-closed huge need, never wrap to the floor.
        val total = try {
            val scores = Math.multiplyExact(Math.multiplyExact(Math.multiplyExact(4L, microBatch.toLong()), Math.addExact(heads, 1L)), padded)
            val base = Math.addExact(Math.multiplyExact(Math.multiplyExact(microBatch.toLong(), BASE_BYTES_PER_EMBEDDING), embedding),
                Math.multiplyExact(LOGIT_BYTES_PER_TOKEN, vocabulary))
            Math.addExact(Math.multiplyExact(Math.addExact(scores, base), SAFETY_PERCENT) / 100, FIXED_BYTES)
        } catch (overflow: ArithmeticException) { return Long.MAX_VALUE }
        return maxOf(FLOOR_BYTES, total)
    }

    /** Estimate for [descriptor] under [placement]; the flat legacy margin when the metadata lacks heads or embedding. */
    fun bytes(descriptor: ModelDescriptor, context: Int, placement: WeightPlacement, flash: Boolean = false): Long {
        val heads = descriptor.attentionHeads; val embedding = descriptor.embeddingLength
        if (heads == null || embedding == null) return RuntimeLimits.RUNTIME_MARGIN_BYTES
        return bytes(heads, embedding, descriptor.vocabularySize ?: 0L, context, microBatch(descriptor, placement, context, flash))
    }

    /** Micro-batch of [placement] for [descriptor]: what the loader uses, so the KV estimate (sliding-window cells depend on it) and the compute buffer agree. */
    fun microBatch(descriptor: ModelDescriptor, placement: WeightPlacement, context: Int, flash: Boolean = false): Int {
        descriptor.microBatchOverride?.let { return it }
        val heads = descriptor.attentionHeads; val embedding = descriptor.embeddingLength
        return if (heads == null || embedding == null) RuntimeLimits.MICRO_BATCH else microBatch(placement, embedding, heads, context, flash)
    }

    /** n_ubatch the loader uses: preset automatic for a resident or mapped load, the activation-bounded choice for the block ring. */
    fun microBatch(placement: WeightPlacement, embedding: Long, heads: Long, context: Int, flash: Boolean): Int = when (placement) {
        WeightPlacement.RESIDENT -> BatchPlanning.AUTOMATIC_RESIDENT
        WeightPlacement.MAPPED -> BatchPlanning.AUTOMATIC_STREAMING
        WeightPlacement.RING -> streamedMicroBatch(embedding, heads, context, flash)
    }

    private const val ACTIVATION_ALLOWANCE = 512L shl 20
    private const val ALIGNMENT = 32L
    private const val EMBEDDING_BUFFERS = 6L
    private const val FEED_FORWARD_BUFFERS = 3L
    private const val FEED_FORWARD_RATIO = 8L

    /** Mirror of choose_streamed_ubatch (native/stream-ubatch.hpp): the largest micro-batch within a 512 MiB activation allowance, 512..2048, never above the context. */
    fun streamedMicroBatch(embedding: Long, heads: Long, context: Int, flash: Boolean): Int {
        val automatic = BatchPlanning.AUTOMATIC_STREAMING
        if (embedding <= 0 || heads <= 0 || context <= 0) return automatic
        val perToken = try {
            Math.addExact(Math.multiplyExact(4L, Math.addExact(Math.multiplyExact(EMBEDDING_BUFFERS, embedding),
                Math.multiplyExact(Math.multiplyExact(FEED_FORWARD_BUFFERS, FEED_FORWARD_RATIO), embedding))),
                if (flash) 0L else Math.multiplyExact(Math.multiplyExact(4L, heads), context.toLong()))
        } catch (overflow: ArithmeticException) { return automatic }
        val limit = minOf(BatchPlanning.MAX, context).toLong()
        val fitting = ACTIVATION_ALLOWANCE / perToken
        val capped = if (fitting >= limit) limit else fitting
        return minOf(maxOf(capped / ALIGNMENT * ALIGNMENT, automatic.toLong()), context.toLong()).toInt()
    }
}
