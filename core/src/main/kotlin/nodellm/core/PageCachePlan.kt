package nodellm.core

/**
 * Kotlin mirror of dense_page_cache_plan (native/placement.hpp): whether the loader leaves a dense model's weights to the page cache
 * and reads the mapping ahead. UI verdicts, the context slider, [AutomaticLimits] and [LoadPlanner] call this instead of charging the
 * whole file as anonymous RAM. The constants and the decision table are pinned against the native code by
 * native/placement-vectors.txt (read by native/placement-tests.cpp and PageCachePlanChecks).
 */
data class PageCachePlan(val pageCache: Boolean, val populate: Boolean) {
    companion object {
        /** kPageCacheCreditBytes: how far below the weights the room may fall (crossover measured ~330 MiB under, docs/automatic-limits.md). */
        const val CREDIT_BYTES = 256L shl 20
        const val PLACEMENT_AUTO = 0
        const val PLACEMENT_PAGE_CACHE = 2
        const val PLACEMENT_BLOCK_RING = 3
        const val PLACEMENT_PAGE_CACHE_PREFETCH = 4

        /** page_cache_room: MemAvailable minus the reserve (KV of the working window plus compute); unknown RAM gives 0. */
        fun room(availableBytes: Long?, reserveBytes: Long): Long =
            if (availableBytes == null || availableBytes <= 0 || reserveBytes >= availableBytes) 0L else availableBytes - reserveBytes

        fun fits(weightBytes: Long, roomBytes: Long): Boolean = weightBytes <= roomBytes + CREDIT_BYTES

        fun decide(weightBytes: Long, mixture: Boolean, roomBytes: Long, placement: Int = PLACEMENT_AUTO, repeatsBlocks: Boolean = false): PageCachePlan {
            val fits = fits(weightBytes, roomBytes)
            if (repeatsBlocks && !mixture) return PageCachePlan(true, placement == PLACEMENT_PAGE_CACHE_PREFETCH || (placement != PLACEMENT_PAGE_CACHE && fits))
            if (placement == PLACEMENT_BLOCK_RING || mixture) return PageCachePlan(false, false)
            if (placement == PLACEMENT_PAGE_CACHE) return PageCachePlan(true, false)
            if (placement == PLACEMENT_PAGE_CACHE_PREFETCH) return PageCachePlan(true, true)
            return PageCachePlan(fits, fits)
        }

        /** The automatic decision for [layout] with [roomBytes] of room; null when the tensor table is unknown. */
        fun forLayout(layout: StreamLayout?, roomBytes: Long, repeatsBlocks: Boolean): PageCachePlan? =
            layout?.takeIf { it.tensorBytes > 0 }?.let { decide(it.tensorBytes, it.mixture, roomBytes, PLACEMENT_AUTO, repeatsBlocks) }
    }
}
