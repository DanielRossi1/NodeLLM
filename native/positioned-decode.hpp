#pragma once
// Decodes tokens either with implicit positions (PositionCursor inactive: identical to the text-only path) or at the cursor.
#include "decode-meter.hpp"
#include "explicit-positions.hpp"
#include <cstdint>

inline int decode_tokens(llama_context *context, StreamedWeights *weights, llama_token *tokens, int32_t count, PositionCursor *cursor) {
    if (!cursor || !cursor->active()) return decode_metered(context, weights, llama_batch_get_one(tokens, count));
    llama_batch batch = llama_batch_init(count, 0, 1);
    for (int32_t i = 0; i < count; ++i) {
        batch.token[i] = tokens[i];
        batch.pos[i] = cursor->take();
        batch.n_seq_id[i] = 1;
        batch.seq_id[i][0] = 0;
        batch.logits[i] = i + 1 == count;  // the last token only, like llama_batch_get_one
    }
    batch.n_tokens = count;
    int result = 0;
    try { result = decode_metered(context, weights, batch); } catch (...) { llama_batch_free(batch); throw; }
    llama_batch_free(batch);
    return result;
}
