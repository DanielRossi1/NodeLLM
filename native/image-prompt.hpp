#pragma once
// A prompt with images as mtmd chunks: the rendered pieces (prompt-segments.hpp) with each image marker replaced by the image
// tokens the projector produces. Tokenization preprocesses the image and so knows its token count before any encode.
#include "engine.hpp"
#include "mtmd.h"
#include <memory>
#include <string>
#include <vector>

struct ChunkDeleter { void operator()(mtmd_input_chunks *chunks) const { mtmd_input_chunks_free(chunks); } };

struct ImagePrompt {
    std::unique_ptr<mtmd_input_chunks, ChunkDeleter> chunks;
    size_t tokens = 0;      // KV cells the prompt takes (text and image tokens)
    llama_pos positions = 0; // n_pos: where the next token goes (M-RoPE images advance less than they have tokens)
    size_t image_tokens = 0;
};

/** [images] are prepared PNG files; throws std::runtime_error (a message for the user) when one is unusable or over the token cap. */
ImagePrompt tokenize_image_prompt(Engine &engine, const std::vector<PromptPiece> &pieces, const std::vector<std::string> &images);
/** Tokens the prompt part of [images] takes (the projector's own begin/end tokens included), without any encode. */
size_t count_image_tokens(Engine &engine, const std::string &image);
