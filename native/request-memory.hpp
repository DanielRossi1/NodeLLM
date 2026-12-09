#pragma once
// KV memory of one generate() request: what survives into the same owner's next request, and what is erased.
#include "abort-signal.hpp"
#include "kv-clear.hpp"
#include "prompt-cache.hpp"
#include "llama.h"
#include <exception>

struct RequestMemory {
    llama_memory_t memory; PromptCache<llama_token> &cache; bool zero; bool keep = false;
    // Set while the prompt is prefilled in partial-kv mode for a named owner: when that signal fired, the unwinding keeps
    // every chunk that finished (llama already rolled the aborted batch back) instead of erasing the whole prompt.
    const AbortSignal *abort_keeps_prefix = nullptr;
    RequestMemory(llama_context *ctx, PromptCache<llama_token> &kept) : memory(llama_get_memory(ctx)), cache(kept),
        zero(kv_clear_zeroes(llama_get_model(ctx), false)) {}
    // Unwinding means a failed decode or callback: zero the buffers then (kv-clear.hpp); a plain cancel needs no zeroing.
    ~RequestMemory() {
        if (keep) return;
        const bool unwinding = std::uncaught_exceptions() > 0;
        if (abort_keeps_prefix && abort_keeps_prefix->fired() && unwinding && llama_memory_seq_rm(memory, 0, static_cast<llama_pos>(cache.tokens.size()), -1)) return;
        llama_memory_clear(memory, zero || unwinding); cache.clear();
    }
};
