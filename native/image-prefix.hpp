#pragma once
// How much of the KV cache an image prompt can keep. Cells of text hold their token; every cell of an image holds [kMediaCell]
// and the image is described by a MediaSpan (prompt-cache.hpp). The prompt is decoded chunk by chunk (mtmd: text, image, text...).
// A prefix is reusable only as WHOLE chunks: the chunk must have the same cells and content (the same text tokens, or the same
// image: content hash, cell count and positions) and every chunk before it too. The cells are then exactly what a full prefill would
// write, because each chunk was decoded by the same call with the same batch split; reusing part of a chunk would change the batch
// composition and so, on a CPU, possibly the last bits of the numbers. Pure: no llama or mtmd types (image-prefix-tests.cpp).
#include "prompt-cache.hpp"
#include <algorithm>
#include <cstdint>
#include <limits>

using CellToken = int32_t;
/** Never a vocabulary token: an image cell cannot match a text token. */
constexpr CellToken kMediaCell = std::numeric_limits<CellToken>::min();

struct CellPrompt { std::vector<CellToken> tokens; std::vector<MediaSpan> media; std::vector<size_t> ends; };

struct ReusablePrefix {
    size_t cells = 0;  // leading cells already in the KV cache
    int position = 0;  // the position where the next cell goes (not the cell count: an image advances by its n_pos)
};

namespace image_prefix {
inline const MediaSpan *span_at(const std::vector<MediaSpan> &media, size_t begin) {
    for (const auto &span : media) if (span.begin == begin) return &span;
    return nullptr;
}
}  // namespace image_prefix

/** Whole leading chunks of [prompt] that [cache] holds for [owner]; the last chunk of the prompt is always decoded (it gives the logits). */
inline ReusablePrefix reusable_image_prefix(const PromptCache<CellToken> &cache, const std::string &owner, const CellPrompt &prompt) {
    ReusablePrefix result;
    if (owner.empty() || owner != cache.owner || cache.chunk_ends.empty() || prompt.ends.size() < 2) return result;
    const size_t chunks = std::min(cache.chunk_ends.size(), prompt.ends.size() - 1);
    size_t begin = 0;
    long hidden = 0;  // cells of the images so far minus their positions
    for (size_t chunk = 0; chunk < chunks; ++chunk) {
        const size_t end = cache.chunk_ends[chunk];
        if (end <= begin || prompt.ends[chunk] != end || end > cache.tokens.size() || end > prompt.tokens.size()) break;
        if ((cache.tokens[begin] == kMediaCell) != (prompt.tokens[begin] == kMediaCell)) break;
        if (cache.tokens[begin] == kMediaCell) {
            const auto *cached = image_prefix::span_at(cache.media, begin);
            const auto *wanted = image_prefix::span_at(prompt.media, begin);
            if (!cached || !wanted || !cached->same_media(*wanted) || wanted->id.empty() || wanted->cells != end - begin) break;
            hidden += static_cast<long>(wanted->cells) - wanted->positions;
        } else if (!std::equal(cache.tokens.begin() + static_cast<long>(begin), cache.tokens.begin() + static_cast<long>(end), prompt.tokens.begin() + static_cast<long>(begin))) {
            break;
        }
        result.cells = end;
        result.position = static_cast<int>(static_cast<long>(end) - hidden);
        begin = end;
    }
    return result;
}
