#pragma once
// How much of the KV cache an image prompt can keep. Cells of text hold their token; every cell of an image holds [kMediaCell]
// and the image is described by a MediaSpan (prompt-cache.hpp). The prompt is decoded chunk by chunk (mtmd: text, image, text...).
// A prefix is reusable as WHOLE chunks (same text tokens, or same image: content hash, cell count and positions; every chunk before
// too) plus WHOLE decode blocks of the next text chunk. The cells are then exactly what a full prefill writes, because each chunk is
// decoded by the same calls with the same batch split. Reusing an arbitrary part of a chunk would move the split and, on a CPU, change
// the last bits of the numbers. Pure: no llama or mtmd types (image-prefix-tests.cpp).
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
    size_t shared = 0;  // identical cells of the next text chunk before alignment to whole blocks (diagnostics)
    int position = 0;  // the position where the next cell goes (not the cell count: an image advances by its n_pos)
};

namespace image_prefix {
inline const MediaSpan *span_at(const std::vector<MediaSpan> &media, size_t begin) {
    for (const auto &span : media) if (span.begin == begin) return &span;
    return nullptr;
}
}  // namespace image_prefix

/** Whole leading chunks of [prompt] that [cache] holds for [owner]; the last chunk of the prompt is always decoded (it gives the logits). */
inline ReusablePrefix reusable_image_prefix(const PromptCache<CellToken> &cache, const std::string &owner, const CellPrompt &prompt, size_t block = 0) {
    ReusablePrefix result;
    if (owner.empty() || owner != cache.owner || cache.chunk_ends.empty() || prompt.ends.size() < 2) return result;
    const size_t chunks = std::min(cache.chunk_ends.size(), prompt.ends.size() - 1);
    size_t begin = 0;
    long hidden = 0;  // cells of the images so far minus their positions
    size_t chunk = 0;
    for (; chunk < chunks; ++chunk) {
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
    // Inside the next text chunk: only whole blocks counted from the chunk start, and only cells the previous PROMPT decoded in blocks
    // (its answer was decoded token by token, so those cells differ in the last bits). The block grid is the decode split of the
    // text chunk (image-text.hpp), so the remainder starts on the same split as in a full prefill.
    if (block == 0 || chunk >= cache.chunk_ends.size() || chunk >= prompt.ends.size() || begin >= prompt.tokens.size()) return result;
    if (cache.tokens[begin] == kMediaCell || prompt.tokens[begin] == kMediaCell || cache.chunk_ends[chunk] <= begin) return result;
    const size_t limit = std::min({cache.chunk_ends[chunk], cache.tokens.size(), prompt.ends[chunk] - 1, prompt.tokens.size()});
    size_t common = 0;
    while (begin + common < limit && cache.tokens[begin + common] == prompt.tokens[begin + common]) ++common;
    result.shared = common;
    common -= common % block;
    if (common == 0) return result;
    result.cells = begin + common;
    result.position = static_cast<int>(static_cast<long>(result.cells) - hidden);
    return result;
}
