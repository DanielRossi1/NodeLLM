#include "image-cells.hpp"

CellPrompt describe_cells(const ImagePrompt &prompt) {
    CellPrompt cells;
    const size_t count = mtmd_input_chunks_size(prompt.chunks.get());
    for (size_t index = 0; index < count; ++index) {
        const auto *chunk = mtmd_input_chunks_get(prompt.chunks.get(), index);
        if (mtmd_input_chunk_get_type(chunk) == MTMD_INPUT_CHUNK_TYPE_TEXT) {
            size_t size = 0;
            const llama_token *text = mtmd_input_chunk_get_tokens_text(chunk, &size);
            cells.tokens.insert(cells.tokens.end(), text, text + size);
            cells.ends.push_back(cells.tokens.size());
            continue;
        }
        const char *id = mtmd_input_chunk_get_id(chunk);
        const size_t size = mtmd_input_chunk_get_n_tokens(chunk);
        cells.media.push_back(MediaSpan{cells.tokens.size(), size, static_cast<int>(mtmd_input_chunk_get_n_pos(chunk)), id ? id : ""});
        cells.tokens.insert(cells.tokens.end(), size, kMediaCell);
        cells.ends.push_back(cells.tokens.size());
    }
    return cells;
}
