#pragma once
// Adapter between the JNI bridge and the streamed weights: budget from the kernel, ring size, and the eval callback.
#include "load-mode.hpp"
#include "stream-weights.hpp"
#include <cstdint>
#include <memory>
#include <string>

/** Headroom kept free of streamed weights (policy; a dense block ring keeps kBlockRingMarginBytes, placement.hpp). Not a device property: the budget itself comes from MemAvailable. */
inline constexpr uint64_t kStreamingMarginBytes = 512ull << 20;
/** Ring slots: one computing, one filled ahead, one in flight; see stream-ring.hpp. */
inline constexpr size_t kStreamingRingSlots = 3;

/** Outcome of opening the weights: the streamed plan (null when the file is mapped whole), its mode and the budget used. */
struct StreamingLoad {
    std::unique_ptr<StreamedWeights> weights;
    LoadMode mode = LoadMode::PlainMmap;
    uint64_t budget_bytes = 0;
    bool populate = false; // PLAIN_MMAP of a dense model that fits the page cache: read the mapping ahead at load
    std::string decision; // load_decision_line of this load, logged by the bridge
};

/**
 * Opens streamed weights for `path` within MemAvailable minus the margin and minus `reserve_bytes` (KV cache and compute).
 * A null `weights` with PlainMmap means the whole model fits the budget; throws when the fixed tensors and the ring do not fit.
 */
StreamingLoad open_streamed_weights(const std::string &path, uint64_t margin_bytes, uint64_t reserve_bytes, int placement = 0);
/** llama.cpp scheduler callback: block markers only (native/streaming-callback.cpp). */
bool streaming_eval_callback(struct ggml_tensor *tensor, bool ask, void *user_data);
