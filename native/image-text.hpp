#pragma once
// Decode of a text chunk of an image prompt in fixed blocks of [block] tokens counted from the chunk start. The block grid does not
// depend on how much was reused, so a prefix of whole blocks kept in the KV cache is bit-identical to a full prefill (image-prefix.hpp).
#include "llama-cpp.h"
#include <cstddef>

/** Decodes tokens[skip..count) at positions position.. in the sequence 0; [skip] must be a multiple of [block]. Returns the llama status
 *  (0 = ok) and sets *next to the position after the last token. Logits only for the last token when [logits_last]. */
int32_t decode_text_blocks(llama_context *context, const llama_token *tokens, size_t count, size_t skip, llama_pos position,
                           int32_t block, bool logits_last, llama_pos *next);
