#include "image-eval.hpp"
#include "image-text.hpp"
#include "kv-growth-guard.hpp"
#include "llama-log.hpp"
#include "mtmd-helper.h"
#include <chrono>
#include <stdexcept>

namespace {
int since_ms(std::chrono::steady_clock::time_point start) {
    return static_cast<int>(std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - start).count());
}

/** Decodes the image embeddings: from the cache when this exact image was encoded before, otherwise encode (and keep) then decode.
 *  Returns the helper status; an encode that was cancelled is never stored. */
int32_t eval_image(Engine &engine, llama_context *context, const mtmd_input_chunk *chunk, llama_pos position, int32_t batch,
                   llama_pos *next, ImageEval &result) {
    auto &vision = *engine.vision;
    const char *id = mtmd_input_chunk_get_id(chunk);
    const std::string key = embedding_key(vision.scope, id ? id : "", mtmd_input_chunk_get_n_tokens(chunk), mtmd_input_chunk_get_n_pos(chunk));
    std::vector<float> *kept = id && *id ? vision.embeddings.find(key) : nullptr;
    std::vector<float> encoded;
    if (kept) {
        result.cache_hits++;
    } else {
        const auto start = std::chrono::steady_clock::now();
        const int32_t status = mtmd_encode_chunk(vision.context, chunk);
        result.encode_ms += since_ms(start);
        if (status != 0) return status;
        if (engine.runtime.abort.fired()) return -1;
        const float *output = mtmd_get_output_embd(vision.context);
        const size_t floats = mtmd_input_chunk_get_n_tokens(chunk) * static_cast<size_t>(llama_model_n_embd_inp(llama_get_model(context)));
        encoded.assign(output, output + floats);
        if (id && *id) vision.embeddings.put(key, encoded);
    }
    const auto start = std::chrono::steady_clock::now();
    const int32_t status = mtmd_helper_decode_image_chunk(vision.context, context, chunk, kept ? kept->data() : encoded.data(), position, 0,
                                                          batch, next, nullptr, nullptr);
    result.image_decode_ms += since_ms(start);
    return status;
}

}  // namespace

ImageEval evaluate_image_prompt(Engine &engine, llama_context *context, ImagePrompt &prompt, const std::function<bool()> &stop,
                                ImageStart start) {
    ImageEval result;
    auto &vision = *engine.vision;
    const size_t count = mtmd_input_chunks_size(prompt.chunks.get());
    if (count == 0 || mtmd_input_chunk_get_type(mtmd_input_chunks_get(prompt.chunks.get(), count - 1)) != MTMD_INPUT_CHUNK_TYPE_TEXT)
        throw std::runtime_error("The prompt must end with text after the image.");
    const int32_t batch = static_cast<int32_t>(llama_n_batch(context));
    KvGrowthGuard growth(kv_bytes_per_token(context));
    llama_pos position = start.cells > 0 ? start.position : 0;
    size_t cell = 0;  // cells of the chunks before this one
    for (size_t index = 0; index < count; ++index) {
        const auto *chunk = mtmd_input_chunks_get(prompt.chunks.get(), index);
        const bool image = mtmd_input_chunk_get_type(chunk) == MTMD_INPUT_CHUNK_TYPE_IMAGE;
        const size_t size = mtmd_input_chunk_get_n_tokens(chunk);
        cell += size;
        const size_t skip = cell - size < start.cells && start.cells < cell ? start.cells - (cell - size) : 0;  // reused blocks of a text chunk
        if (skip > 0 && (image || skip % static_cast<size_t>(batch) != 0)) throw std::logic_error("A reused prefix must end at a chunk edge or a text block.");
        if (cell <= start.cells) continue;  // the KV cache already holds this whole chunk
        if (stop()) { result.cancelled = true; return result; }
        if (!growth.allows(size - skip)) { result.cancelled = result.low_memory = true; return result; }
        // A bidirectional image block must fit one physical batch (llama_decode splits per n_ubatch otherwise).
        if (image && mtmd_decode_use_non_causal(vision.context, chunk) && size > llama_n_ubatch(context))
            throw std::runtime_error("The image does not fit one decode batch of this model: raise the batch size or lower the image token cap.");
        const auto began = std::chrono::steady_clock::now();
        llama_pos next = position;
        int32_t status = 0;
        if (image) {
            status = eval_image(engine, context, chunk, position, batch, &next, result);
            result.images++;
        } else {
            size_t length = 0;
            const llama_token *text = mtmd_input_chunk_get_tokens_text(chunk, &length);
            status = decode_text_blocks(context, text, length, skip, position, batch, index + 1 == count, &next);
        }
        if (!image) result.text_ms += since_ms(began);
        // An aborted encode or decode leaves partial output: it is discarded with the whole turn, never decoded further.
        if (engine.runtime.abort.fired() || stop()) { result.cancelled = true; return result; }
        if (status != 0) throw std::runtime_error("The image could not be evaluated by the model (code " + std::to_string(status) + ").");
        position = next;
    }
    result.next_position = position;
    if (start.cells == 0 && position != prompt.positions) record_native_log("image prompt position " + std::to_string(position) + " differs from n_pos " + std::to_string(prompt.positions));
    return result;
}
