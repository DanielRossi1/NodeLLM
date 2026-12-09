#pragma once
// Policy for llama_memory_clear. [data] = true also zeroes the KV/state buffers, which costs O(buffer size) and touches every
// page. A clean reset of an attention-only model never needs it: stale cells are finite values written by earlier successful
// decodes and the attention mask hides them. Zeroing stays on for
//  - recurrent and hybrid models: llama.cpp initialises recurrent state with "* 0", so a leftover NaN would survive;
//  - after a failed decode or an exception: the buffers may hold partial or non-finite writes.
#include <llama.h>

/** True when clearing must also zero the buffers. [model] may be null (zero: the conservative answer). */
inline bool kv_clear_zeroes(const llama_model *model, bool after_failure) {
    return after_failure || !model || llama_model_is_recurrent(model) || llama_model_is_hybrid(model);
}

inline void clear_kv(llama_context *context, bool after_failure = false) {
    llama_memory_clear(llama_get_memory(context), kv_clear_zeroes(llama_get_model(context), after_failure));
}
