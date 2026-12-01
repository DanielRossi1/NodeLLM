#pragma once
// How a request reuses the llama memory it finds at its start. Pure (no llama): the memory is injected, so the rule is
// testable with a fake memory (native/prefix-reuse-tests.cpp).
//
// partial-kv: attention KV cells can be truncated to any earlier position, so the leftover tokens of the previous request
//             of the same owner are kept and truncated to the common prefix (the previous behaviour, unchanged).
// exact-state: recurrent or hybrid memory (Gated DeltaNet, Mamba) cannot be truncated to an arbitrary position. Only an
//             exact snapshot of the stable prefix, taken after decoding exactly those tokens, is reused. Leftover state of
//             the previous request is never continued, and seq_rm is never called with a partial range.
#include <cstddef>

enum class PrefixReuseMode : int { PartialKv = 0, ExactState = 1 };

inline PrefixReuseMode prefix_reuse_mode_for(bool recurrent_or_hybrid) {
    return recurrent_or_hybrid ? PrefixReuseMode::ExactState : PrefixReuseMode::PartialKv;
}

inline const char *prefix_reuse_mode_name(PrefixReuseMode mode) {
    return mode == PrefixReuseMode::ExactState ? "exact-state" : "partial-kv";
}

/** Leftover tokens of the previous request count as reusable only in partial-kv mode. */
inline size_t candidate_reuse(PrefixReuseMode mode, size_t leftover_tokens) {
    return mode == PrefixReuseMode::ExactState ? 0 : leftover_tokens;
}

/**
 * Settles the memory before decoding and returns the number of leading tokens that are really in it.
 * [reused] is what the caller believes is in memory: an exact restore (both modes) or a truncatable leftover (partial-kv).
 * - partial-kv: truncates to [reused]; when llama refuses, the memory is emptied and 0 is returned.
 * - exact-state: never truncates. A non-zero [reused] only comes from an exact restore, which already left the memory
 *   holding exactly those tokens, so nothing is touched; zero empties the memory so no leftover state survives.
 * [Memory] provides `bool seq_rm(size_t from)` (removes positions >= from of sequence 0) and `void clear()`.
 */
template <typename Memory>
size_t settle_turn_memory(PrefixReuseMode mode, size_t reused, Memory &memory) {
    if (reused > 0 && mode == PrefixReuseMode::PartialKv && !memory.seq_rm(reused)) reused = 0;
    if (reused == 0) memory.clear();
    return reused;
}
