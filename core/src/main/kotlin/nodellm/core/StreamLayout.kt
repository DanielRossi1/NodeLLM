package nodellm.core

/**
 * RAM the native streamed loader needs for the weights, from the GGUF tensor table, with the rules of native/stream-plan.cpp:
 * every tensor is packed 64-byte aligned inside its layer. Block streaming keeps the non-block tensors resident and a ring
 * of [RING_SLOTS] slots of the largest block. A mixture of experts can keep every non-expert tensor resident instead and
 * leave the expert matrices in the file mapping; the loader takes the cheaper plan that fits.
 */
data class StreamLayout(val fixedBytes: Long, val largestBlockBytes: Long, val nonExpertBytes: Long, val mixture: Boolean,
                        /** Sum of the tensor sizes in the file (native weight_bytes): what the page cache holds when the model is mapped. */
                        val tensorBytes: Long = 0L,
                        /** The graph runs its blocks more than once per token (nanbeige): only the file mapping can serve it. */
                        val repeatsBlocks: Boolean = false) {
    /** Weights RAM of the plan the native loader uses when it fits: the cheaper of the two when this is a mixture. */
    val requiredWeightsBytes: Long get() {
        val ring = Math.addExact(fixedBytes, Math.multiplyExact(RING_SLOTS, largestBlockBytes))
        return if (mixture) minOf(nonExpertBytes, ring) else ring
    }

    companion object {
        const val RING_SLOTS = 3L
        /** Kept free of streamed weights by the native loader for a mixture (kStreamingMarginBytes in native/streaming-setup.hpp). */
        const val HEADROOM_BYTES = 512L shl 20
        /** Kept free by the loader for a dense block ring (kBlockRingMarginBytes): the resident prefix fills free RAM, so MemAvailable stays above 1 GiB after the load. */
        const val RING_MARGIN_BYTES = 1L shl 30
        private const val ALIGNMENT = 64L
        private val BLOCK = Regex("^blk\\.(\\d+)\\.")

        /** RAM charged to a streamed load: weights plus the native headroom of the ring (a mapped file, largestBlockBytes 0, has none:
         *  the runtime margin the caller adds is its only reserve, as in native/placement.hpp). Null when the layout is unknown. */
        fun charge(layout: StreamLayout?): Long? = layout?.let {
            val headroom = when { it.largestBlockBytes == 0L -> 0L; it.mixture -> HEADROOM_BYTES; else -> RING_MARGIN_BYTES }
            runCatching { Math.addExact(it.requiredWeightsBytes, headroom) }.getOrNull()
        }

        /** Null when a tensor type is unknown or the model has no transformer blocks: the verdict then stays UNKNOWN.
         *  A graph that repeats its blocks ([repeatsBlocks], nanbeige) cannot use the ring: the loader maps the whole file, so
         *  every weight byte is charged (native/placement.hpp). */
        fun from(tensors: List<TensorSpan>, repeatsBlocks: Boolean = false): StreamLayout? {
            // Exact sums: individually valid tensor sizes can still overflow their totals; that is an unknown layout, not a negative charge.
            try {
                var fixed = 0L; var nonExpert = 0L; var raw = 0L
                val blockTotals = HashMap<Int, Long>()
                for (tensor in tensors) {
                    val bytes = tensor.bytes ?: return null
                    raw = Math.addExact(raw, bytes)
                    val packed = align(bytes)
                    val expert = tensor.name.endsWith("_exps.weight")
                    if (!expert) nonExpert = Math.addExact(nonExpert, packed)
                    val block = BLOCK.find(tensor.name)?.groupValues?.get(1)?.toIntOrNull()
                    if (block == null) fixed = Math.addExact(fixed, packed) else blockTotals[block] = Math.addExact(blockTotals[block] ?: 0L, packed)
                }
                if (blockTotals.isEmpty()) return null
                val mixture = tensors.any { it.name.endsWith("_exps.weight") }
                if (repeatsBlocks) return StreamLayout(blockTotals.values.fold(fixed) { acc, v -> Math.addExact(acc, v) }, 0L, nonExpert, false, raw, true)
                return StreamLayout(fixed, blockTotals.values.maxOf { it }, nonExpert, mixture, raw)
            } catch (overflow: ArithmeticException) { return null }
        }

        private fun align(bytes: Long): Long = Math.multiplyExact(Math.floorDiv(Math.addExact(bytes, ALIGNMENT - 1), ALIGNMENT), ALIGNMENT)

    }
}

private val STREAM_BLOCK = Regex("^blk\\.(\\d+)\\.")

/** Streaming form of [StreamLayout.from]: aggregates each tensor as it is parsed, so a maximal table is never retained whole. */
class StreamAccumulator {
    private var fixed = 0L; private var nonExpert = 0L; private var raw = 0L; private var unknown = false; private var tensors = 0
    private val blockTotals = HashMap<Int, Long>(); private var mixture = false
    /** Single-file diffusion structure (UNet + text encoder + VAE by tensor name), seen while aggregating. */
    var diffusionModel = false; private set
    var condStage = false; private set
    var firstStage = false; private set
    var clipG = false; private set

    /** Weight elements per ggml type (tensors of two or more dimensions): the dominant type names the quantisation. */
    private val weightElements = HashMap<Int, Long>()
    /** ggml type holding most weight elements, or null when the table has no weight tensor. */
    val dominantType: Int? get() = weightElements.maxByOrNull { it.value }?.key

    fun add(tensor: TensorSpan) {
        tensors++
        if (tensor.dims.size >= 2) runCatching { tensor.dims.fold(1L) { total, dimension -> Math.multiplyExact(total, dimension) } }
            .onSuccess { weightElements.merge(tensor.type, it, Long::plus) } // an overflowing shape is left out of the tally
        when {
            tensor.name.startsWith("model.diffusion_model.") -> diffusionModel = true
            tensor.name.startsWith("cond_stage_model.") -> { condStage = true; if (tensor.name.contains("clip_g") || tensor.name.startsWith("cond_stage_model.1.")) clipG = true }
            tensor.name.startsWith("first_stage_model.") -> firstStage = true
        }
        if (unknown) return
        val bytes = tensor.bytes ?: run { unknown = true; return }
        try {
            raw = Math.addExact(raw, bytes)
            val packed = Math.multiplyExact(Math.floorDiv(Math.addExact(bytes, 63), 64), 64)
            val expert = tensor.name.endsWith("_exps.weight")
            if (expert) mixture = true else nonExpert = Math.addExact(nonExpert, packed)
            val block = STREAM_BLOCK.find(tensor.name)?.groupValues?.get(1)?.toIntOrNull()
            if (block == null) fixed = Math.addExact(fixed, packed) else blockTotals[block] = Math.addExact(blockTotals[block] ?: 0L, packed)
        } catch (overflow: ArithmeticException) { unknown = true }
    }

    fun finish(repeatsBlocks: Boolean): StreamLayout? {
        if (unknown || tensors == 0 || blockTotals.isEmpty()) return null
        return try {
            if (repeatsBlocks) StreamLayout(blockTotals.values.fold(fixed) { acc, v -> Math.addExact(acc, v) }, 0L, nonExpert, false, raw, true)
            else StreamLayout(fixed, blockTotals.values.maxOf { it }, nonExpert, mixture, raw)
        } catch (overflow: ArithmeticException) { null }
    }
}
