package nodellm.core

/**
 * Where a load keeps its weights, which decides how much of the RAM verdict is anonymous memory:
 * [RESIDENT] copies them into anonymous RAM (repack buffers included, micro-batch 256); [MAPPED] leaves a dense model in the file
 * mapping so the pages are evictable page cache (micro-batch 512, native PLAIN_MMAP); [RING] reads blocks into a ring behind a
 * resident prefix (micro-batch chosen by the loader, see [ComputeBuffer.streamedMicroBatch]).
 */
enum class WeightPlacement {
    RESIDENT, MAPPED, RING;

    /** Wording of the verdict in the app: where the weights live and what that costs. */
    val label: String get() = when (this) {
        RESIDENT -> "fits in RAM"
        MAPPED -> "fits, mapped from storage (slower)"
        RING -> "fits, streamed from storage in blocks (much slower)"
    }
}
