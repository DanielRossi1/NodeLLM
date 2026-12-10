#pragma once
// Evaluates the chunks of an image prompt into the KV cache of the single sequence, one chunk at a time, so a cancel is honoured
// at every chunk edge and, through the encoder callback (vision-projector.cpp), between graph nodes of an image encode.
// Runs under the engine lock only: mtmd_helper_eval_chunk_single is not thread-safe. Resources are never freed while it runs.
#include "image-prompt.hpp"
#include <functional>

struct ImageEval {
    bool cancelled = false;   // stopped by the caller's cancel or by the abort signal; nothing of this turn is kept
    bool low_memory = false;  // the KV cache could not grow safely (kv-growth-guard.hpp)
    llama_pos next_position = 0;
    int encode_ms = 0;        // projector forward passes only; zero when every image came from the embedding cache
    int image_decode_ms = 0;  // decode of the image embeddings into KV (the language model over the image tokens)
    int text_ms = 0;          // decode of the text chunks
    int images = 0;
    int cache_hits = 0;       // images whose embeddings were reused instead of encoded
};

/** What the KV cache already holds: [cells] leading cells (always a chunk edge: image-prefix.hpp) ending at [position] (image-prefix.hpp). */
struct ImageStart { size_t cells = 0; llama_pos position = 0; };

/** Throws std::runtime_error for a failed encode or decode that was not a cancel. The last chunk must be text: it gets the logits. */
ImageEval evaluate_image_prompt(Engine &engine, llama_context *context, ImagePrompt &prompt, const std::function<bool()> &stop,
                              ImageStart start = {});
