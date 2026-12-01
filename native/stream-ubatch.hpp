#pragma once
// Micro-batch (n_ubatch) for block-streamed loads. Pure C++ (no llama dependency) so host tests run without the library.
//
// Why: every ubatch makes one full pass over the streamed weights (native/stream-ring.cpp). A prompt of P tokens run in
// ubatches of U tokens reads about ceil(P / U) * S bytes from storage, S being the streamed bytes per pass. Prefill is
// I/O-bound, roughly ceil(P / U) * max(S / bandwidth, compute per pass), because the ring reads ahead while computing.
// Doubling U halves the passes; the price is activation memory only.
//
// Activation memory, f32 upper bound per token of one ubatch (the public API does not expose the feed-forward width F):
//   per_token = 4 * (kEmbeddingBuffers * E + kFeedForwardBuffers * F) + 4 * H * C   with F <= kFeedForwardRatio * E
//   = 120 * E + 4 * H * C   (E embedding width, H attention heads, C context)
// The 4 * H * C term is the KQ row, materialized only without flash attention; with flash attention it is dropped.
// Choice: U = max(floor(allowance / per_token) rounded down to 32, 512), clamped to the context C and to 2048.
// The automatic 512 is the floor because it already runs on the phone: a smaller ubatch would be a regression.
// Monotonic in the allowance; unknown dimensions keep the fallback.
#include <algorithm>
#include <cstdint>

inline constexpr uint64_t kStreamedActivationAllowanceBytes = 512ull << 20; // RuntimeLimits.RUNTIME_MARGIN_BYTES
inline constexpr uint32_t kAutomaticStreamingBatch = 512;                  // BatchPlanning.AUTOMATIC_STREAMING
inline constexpr uint32_t kMaximumUbatch = 2048;                           // BatchPlanning.MAX
inline constexpr uint32_t kUbatchAlignment = 32;
inline constexpr uint64_t kEmbeddingBuffers = 6;   // residual, norms, q/k/v, attention output, logits share
inline constexpr uint64_t kFeedForwardBuffers = 3; // gate, up and their product
inline constexpr uint64_t kFeedForwardRatio = 8;   // upper bound of F / E used when F is not known

/** Upper bound of activation bytes per token of one ubatch (see the formula above). */
inline uint64_t activation_bytes_per_token(uint32_t embedding, uint32_t heads, uint32_t context, bool flash_attention) {
    const uint64_t feed_forward = kFeedForwardBuffers * kFeedForwardRatio * embedding;
    const uint64_t kq_row = flash_attention ? 0 : 4ull * heads * context;
    return 4ull * (kEmbeddingBuffers * embedding + feed_forward) + kq_row;
}

/** Ubatch within `allowance_bytes`, never below the automatic 512 and never above the context; `fallback` when a dimension is 0. */
inline uint32_t choose_streamed_ubatch(uint32_t embedding, uint32_t heads, uint32_t context, bool flash_attention,
                                       uint64_t allowance_bytes, uint32_t fallback) {
    const uint64_t per_token = activation_bytes_per_token(embedding, heads, context, flash_attention);
    if (embedding == 0 || heads == 0 || context == 0 || per_token == 0) return fallback;
    const uint32_t limit = std::min(kMaximumUbatch, context);
    const uint64_t fitting = allowance_bytes / per_token;
    const uint32_t capped = fitting >= limit ? limit : static_cast<uint32_t>(fitting);
    const uint32_t aligned = capped / kUbatchAlignment * kUbatchAlignment;
    return std::min(std::max(aligned, kAutomaticStreamingBatch), context);
}
