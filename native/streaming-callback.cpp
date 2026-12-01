#include "streaming-setup.hpp"
#include "ggml.h"
#include <cstdlib>
#include <cstring>

namespace {
/** Parses "attn_norm-<N>", the per-block marker that llama.cpp names with cb(cur, "attn_norm", il). */
bool marker_layer(const char *name, int &layer) {
    static const char prefix[] = "attn_norm-";
    if (std::strncmp(name, prefix, sizeof(prefix) - 1) != 0) return false;
    const char *digits = name + sizeof(prefix) - 1;
    if (*digits < '0' || *digits > '9') return false;
    char *end = nullptr;
    const long value = std::strtol(digits, &end, 10);
    if (*end != '\0' || value > 1000000) return false;
    layer = static_cast<int>(value);
    return true;
}
} // namespace

/**
 * Splits the graph at block markers only. Before a block computes, its streamed weights must be in their slot
 * (block_begin waits for the reader); after its marker node ran, the ring may refill the slots it no longer needs.
 * Throws when a streamed read failed, which aborts the decode instead of computing with stale weights.
 */
bool streaming_eval_callback(ggml_tensor *tensor, bool ask, void *user_data) {
    auto *weights = static_cast<StreamedWeights *>(user_data);
    int layer = 0;
    if (!marker_layer(tensor->name, layer)) return false;
    if (ask) {
        weights->ring().block_begin(layer);
        return true;
    }
    weights->ring().block_end(layer);
    return true;
}
