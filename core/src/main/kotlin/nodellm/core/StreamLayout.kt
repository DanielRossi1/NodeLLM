package nodellm.core

/**
 * RAM the native streamed loader needs for the weights, from the GGUF tensor table, with the rules of native/stream-plan.cpp:
 * every tensor is packed 64-byte aligned inside its layer. Block streaming keeps the non-block tensors resident and a ring
 * of [RING_SLOTS] slots of the largest block. A mixture of experts can keep every non-expert tensor resident instead and
 * leave the expert matrices in the file mapping; the loader takes the cheaper plan that fits.
 */
data class StreamLayout(val fixedBytes: Long, val largestBlockBytes: Long, val nonExpertBytes: Long, val mixture: Boolean) {
    /** Weights RAM of the plan the native loader uses when it fits: the cheaper of the two when this is a mixture. */
    val requiredWeightsBytes: Long get() {
        val ring = Math.addExact(fixedBytes, RING_SLOTS * largestBlockBytes)
        return if (mixture) minOf(nonExpertBytes, ring) else ring
    }

    companion object {
        const val RING_SLOTS = 3L
        /** Kept free of streamed weights by the native loader (kStreamingMarginBytes in native/streaming-setup.hpp). */
        const val HEADROOM_BYTES = 512L shl 20
        private const val ALIGNMENT = 64L
        private val BLOCK = Regex("^blk\\.(\\d+)\\.")

        /** RAM charged to a streamed load: weights plus the native headroom. Null when the layout is unknown. */
        fun charge(layout: StreamLayout?): Long? = layout?.let { runCatching { Math.addExact(it.requiredWeightsBytes, HEADROOM_BYTES) }.getOrNull() }

        /** Null when a tensor type is unknown or the model has no transformer blocks: the verdict then stays UNKNOWN. */
        fun from(tensors: List<TensorSpan>): StreamLayout? {
            var fixed = 0L; var nonExpert = 0L
            val blockTotals = HashMap<Int, Long>()
            for (tensor in tensors) {
                val packed = align(tensor.bytes ?: return null)
                val expert = tensor.name.endsWith("_exps.weight")
                if (!expert) nonExpert += packed
                val block = BLOCK.find(tensor.name)?.groupValues?.get(1)?.toIntOrNull()
                if (block == null) fixed += packed else blockTotals[block] = (blockTotals[block] ?: 0L) + packed
            }
            if (blockTotals.isEmpty()) return null
            return StreamLayout(fixed, blockTotals.values.maxOf { it }, nonExpert, tensors.any { it.name.endsWith("_exps.weight") })
        }

        private fun align(bytes: Long): Long = Math.multiplyExact(Math.floorDiv(Math.addExact(bytes, ALIGNMENT - 1), ALIGNMENT), ALIGNMENT)
    }
}
