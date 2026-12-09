#pragma once
// Pure limits of one speculative step (no llama symbols, host-testable): how much context is left and how long a
// draft may be before it is proposed, so a verification batch never overruns the context, the decode batch sizes
// or the tokens the caller still wants.
#include "draft-policy.hpp"
#include <algorithm>
#include <cstddef>
#include <cstdint>

// Free positions of the sequence: the smaller of the context and the per-sequence window, minus the next position.
inline int context_free(int64_t n_ctx, int64_t n_ctx_seq, int64_t position) {
    const int64_t limit = n_ctx_seq > 0 ? std::min(n_ctx, n_ctx_seq) : n_ctx;
    return static_cast<int>(std::clamp<int64_t>(limit - position, 0, INT32_MAX));
}

// Longest draft whose batch [first, draft...] fits everywhere; `remaining` counts the token being decided (>= 1).
inline int draft_cap(int max_draft, int remaining, int ctx_free, int n_batch, int n_ubatch) {
    int cap = std::min({max_draft, remaining - 1, ctx_free - 1, n_batch - 1, n_ubatch - 1, BatchCostModel::kMaxRows - 2});
    return std::max(cap, 0);
}

// The bonus token (drawn from the row after the last draft token) is used only if the caller wants one more token.
inline bool bonus_wanted(int remaining, size_t draft) { return remaining > 1 + static_cast<int>(draft); }
