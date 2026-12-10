#include "image-text.hpp"

int32_t decode_text_blocks(llama_context *context, const llama_token *tokens, size_t count, size_t skip, llama_pos position,
                           int32_t block, bool logits_last, llama_pos *next) {
    llama_batch_ext_ptr batch(llama_batch_ext_init(context));
    llama_pos at = position;
    for (size_t i = skip; i < count;) {
        llama_batch_ext_clear(batch.get());
        int32_t added = 0, last = -1;
        for (; i < count && added < block; ++i, ++added) {
            last = llama_batch_ext_add_token(batch.get(), 0, tokens[i]);
            if (last < 0) return -1;
            const llama_pos pos = at++;
            llama_batch_ext_set_pos(batch.get(), last, &pos);
        }
        if (logits_last && i == count) llama_batch_ext_set_output_logits(batch.get(), last, true);
        const int32_t status = llama_process(context, LLAMA_PROCESS_TYPE_DECODE, batch.get());
        if (status != 0) return status;
    }
    *next = at;
    return 0;
}
