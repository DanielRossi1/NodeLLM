#pragma once
// Where the weights of a model that does not fit the resident budget live (docs/automatic-limits.md, "Placement of dense weights").
// A dense model whose weights fit the RAM the kernel can give the page cache is mapped from the file (PLAIN_MMAP): the pages are
// evictable, nothing is copied and nothing is read twice. Block streaming (resident prefix plus a ring) only wins when the file is
// much larger than the free RAM; mixtures of experts keep their own plan (expert mapping, stream-plan.hpp).
#include "streaming-budget.hpp"
#include "streaming-layout.hpp"
#include <algorithm>
#include <optional>
#include <vector>

/** LoadRequest.placement: automatic, forced page-cache mapping, forced legacy block streaming (diagnostics and measurements only). */
inline constexpr int kPlacementAuto = 0, kPlacementPageCache = 2, kPlacementBlockRing = 3, kPlacementPageCachePrefetch = 4;

/**
 * How far below the weights the room may fall. The reserve the app sends is conservative (its KV estimate of the hybrid Qwen3.5-4B is
 * 459 MiB for 8192 positions, the runtime allocates 96 MiB, and the runtime margin of 512 MiB is an allowance for a 303 MiB compute
 * buffer). Measured on the SM-A528B with that model (2604 MiB, reserve 971 MiB) and non-compressible ballast: 3615 MiB free
 * (room 40 MiB over the weights) decoded at 5.8 tokens/s from the page cache, 3333 MiB (242 MiB under) at 2.2, 3143 MiB (432 MiB under)
 * at 0.4-0.6 and 2915 MiB at 0.4, against 0.8-1.2 for the block ring: the crossover lies near 330 MiB under, the credit stays inside it.
 */
inline constexpr uint64_t kPageCacheCreditBytes = 256ull << 20;

/** MemAvailable minus the reserve (KV of the working window plus the compute buffer, see core StreamingReserve). Unknown RAM gives 0. */
inline uint64_t page_cache_room(std::optional<uint64_t> available, uint64_t reserve_bytes) { return prefetch_budget(available, 0, reserve_bytes); }

inline bool has_expert_tensors(const std::vector<NamedRange> &tensors) {
    for (const auto &tensor : tensors) if (is_expert_tensor(tensor.name)) return true;
    return false;
}

inline uint64_t weight_bytes(const std::vector<NamedRange> &tensors) {
    uint64_t total = 0;
    for (const auto &tensor : tensors) total += tensor.size;
    return total;
}

/**
 * Margin of a dense block ring: its resident prefix takes everything the budget leaves, so without a larger floor MemAvailable fell to
 * 1018 MiB after a Qwen3-4B Q8_0 load (build/x10/ram-audit). With this margin and a reserve that covers KV and compute, MemAvailable
 * stays above 1 GiB after the load (core StreamLayout.RING_MARGIN_BYTES). Mixtures keep kStreamingMarginBytes: expert mapping fills nothing.
 */
inline constexpr uint64_t kBlockRingMarginBytes = 1ull << 30;

/** Margin kept free of the ring's resident prefix: dense models use the larger block-ring floor, mixtures the caller's margin. */
inline uint64_t ring_margin(const std::vector<NamedRange> &tensors, uint64_t margin_bytes) {
    return has_expert_tensors(tensors) ? margin_bytes : std::max(margin_bytes, kBlockRingMarginBytes);
}

struct PageCachePlan { bool page_cache = false; bool populate = false; };

/**
 * Whether a dense model's weights are left to the page cache and whether the mapping is read ahead at load (MAP_POPULATE: one
 * sequential read instead of a cold start of random 4 KiB faults). A forced placement overrides the measurement; mixtures never take this path.
 */
inline PageCachePlan dense_page_cache_plan(const std::vector<NamedRange> &tensors, uint64_t room_bytes, int placement, bool repeats_blocks = false) {
    const bool fits = weight_bytes(tensors) <= room_bytes + kPageCacheCreditBytes;
    // A looped graph (nanbeige) runs every block num_loops times per token: the ring sweeps blocks once, in order, so only the mapping can serve it.
    if (repeats_blocks && !has_expert_tensors(tensors)) return {true, placement == kPlacementPageCachePrefetch || (placement != kPlacementPageCache && fits)};
    if (placement == kPlacementBlockRing || has_expert_tensors(tensors)) return {};
    if (placement == kPlacementPageCache) return {true, false};
    if (placement == kPlacementPageCachePrefetch) return {true, true};
    return {fits, fits};
}
