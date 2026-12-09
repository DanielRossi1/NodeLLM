#pragma once
// Prompt chunks as decode batches with sparse logits. llama_batch_get_one marks the last token of every chunk as an
// output (the 248k-row LM head runs once per chunk); here only the final prompt token of the whole prompt is, so
// every earlier chunk skips the head. Positions and sequence ids stay implicit, exactly like llama_batch_get_one.
// The flag buffer is reused across chunks; it is owned by this object (RAII), the batch is a view valid until the next view().
#include "llama.h"
#include <cstdint>
#include <vector>

class PromptBatch {
public:
    llama_batch view(llama_token *tokens, size_t count, bool logits_on_last) {
        flags_.assign(count, 0);
        if (logits_on_last && count > 0) flags_[count - 1] = 1;
        llama_batch batch{};
        batch.n_tokens = static_cast<int32_t>(count);
        batch.token = tokens;
        batch.logits = flags_.data();
        return batch;
    }

private:
    std::vector<int8_t> flags_;
};
