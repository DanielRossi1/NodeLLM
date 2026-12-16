#pragma once
#include <algorithm>
#include <cstddef>

// One prefill pass over tokens [from, end). Batches are at most `chunk` tokens and never cross `boundary` while capturing,
// so the snapshot is taken exactly at the boundary. Cancellation is polled before each batch: a cancelled pass stops at
// the batch edge it reached and reports it, and a warm-up that stops before the boundary saves nothing.
struct PrefillPass {
    size_t decoded_to; // offset reached; equals `end` unless the pass was cancelled
    bool cancelled;
    bool low_memory = false; // the pass stopped because the KV cache could not grow safely (kv-growth-guard.hpp); also reports cancelled
    bool prefix_skipped = false; // the prefix snapshot at the boundary was not saved (prefix-snapshot-memory.hpp)
};

template <class Cancelled, class Decode, class Save>
PrefillPass run_prefill_batches(size_t from, size_t end, size_t boundary, bool capture, size_t chunk,
                                Cancelled cancelled, Decode decode, Save save) {
    size_t offset = from;
    while (offset < end) {
        if (cancelled()) return {offset, true};
        const size_t bound = capture && offset < boundary ? boundary : end;
        const size_t count = std::min(chunk, bound - offset);
        decode(offset, count);
        offset += count;
        if (capture && offset == boundary) save(offset);
    }
    return {offset, false};
}
