#include "streaming-setup.hpp"
#include "streaming-layout.hpp"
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

/** Every node that reads a ring tensor must do so inside that tensor's block (walk.ring_read). Views are traced to their source. */
void check_ring_reads(StreamedWeights &weights, const ggml_tensor *node) {
    for (int index = 0; index < GGML_MAX_SRC; ++index) {
        const ggml_tensor *source = node->src[index];
        if (!source || !source->data || !weights.in_ring(source->data)) continue;
        const ggml_tensor *root = source->view_src ? source->view_src : source;
        const auto block = block_index(root->name);
        weights.walk().ring_read(block ? *block : -1);
    }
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
    const bool marker = marker_layer(tensor->name, layer);
    if (ask) { // before the node runs: order violations throw here, ahead of the kernel that would read stale weights
        if (marker) weights->walk().marker(layer);
        check_ring_reads(*weights, tensor);
    }
    if (!ask && std::strcmp(tensor->name, "result_norm") == 0 && weights->streams_blocks()) {
        weights->ring().finish_sweep(); // end of a sweep: the post layers that follow read no streamed weight
        return false;
    }
    if (!marker) return false;
    if (ask) {
        weights->ring().block_begin(layer);
        return true;
    }
    weights->ring().block_end(layer);
    return true;
}
