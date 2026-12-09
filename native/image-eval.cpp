#include "image-eval.hpp"
#include "kv-growth-guard.hpp"
#include "llama-log.hpp"
#include "mtmd-helper.h"
#include <chrono>
#include <stdexcept>

ImageEval evaluate_image_prompt(Engine &engine, llama_context *context, ImagePrompt &prompt, const std::function<bool()> &stop) {
    ImageEval result;
    auto &vision = *engine.vision;
    const size_t count = mtmd_input_chunks_size(prompt.chunks.get());
    if (count == 0 || mtmd_input_chunk_get_type(mtmd_input_chunks_get(prompt.chunks.get(), count - 1)) != MTMD_INPUT_CHUNK_TYPE_TEXT)
        throw std::runtime_error("The prompt must end with text after the image.");
    const int32_t batch = static_cast<int32_t>(llama_n_batch(context));
    KvGrowthGuard growth(kv_bytes_per_token(context));
    llama_pos position = 0;
    for (size_t index = 0; index < count; ++index) {
        const auto *chunk = mtmd_input_chunks_get(prompt.chunks.get(), index);
        const bool image = mtmd_input_chunk_get_type(chunk) == MTMD_INPUT_CHUNK_TYPE_IMAGE;
        if (stop()) { result.cancelled = true; return result; }
        if (!growth.allows(mtmd_input_chunk_get_n_tokens(chunk))) { result.cancelled = result.low_memory = true; return result; }
        // A bidirectional image block must fit one physical batch (llama_decode splits per n_ubatch otherwise).
        if (image && mtmd_decode_use_non_causal(vision.context, chunk) &&
            mtmd_input_chunk_get_n_tokens(chunk) > llama_n_ubatch(context))
            throw std::runtime_error("The image does not fit one decode batch of this model: raise the batch size or lower the image token cap.");
        const auto start = std::chrono::steady_clock::now();
        llama_pos next = position;
        const int32_t status = mtmd_helper_eval_chunk_single(vision.context, context, chunk, position, 0, batch, index + 1 == count, &next);
        if (image) {
            result.images++;
            result.encode_ms += static_cast<int>(std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - start).count());
        }
        // An aborted encode or decode leaves partial output: it is discarded with the whole turn, never decoded further.
        if (engine.runtime.abort.fired() || stop()) { result.cancelled = true; return result; }
        if (status != 0) throw std::runtime_error("The image could not be evaluated by the model (code " + std::to_string(status) + ").");
        position = next;
    }
    result.next_position = position;
    if (position != prompt.positions) record_native_log("image prompt position " + std::to_string(position) + " differs from n_pos " + std::to_string(prompt.positions));
    return result;
}
