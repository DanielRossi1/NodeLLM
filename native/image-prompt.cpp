#include "image-prompt.hpp"
#include "image-parts.hpp"
#include "prompt-controls.hpp"
#include "mtmd-helper.h"
#include <deque>

namespace {
constexpr uint32_t kMaxImageSide = 2048;  // prepared images are far smaller (ImageLimits); a larger PNG did not come from the preparer
struct BitmapDeleter { void operator()(mtmd_bitmap *bitmap) const { mtmd_bitmap_free(bitmap); } };
using Bitmap = std::unique_ptr<mtmd_bitmap, BitmapDeleter>;

Bitmap decode_image(const VisionContext &vision, const std::string &png) {
    auto wrapper = mtmd_helper_bitmap_init_from_buf(vision.context, reinterpret_cast<const unsigned char *>(png.data()), png.size(), false,
                                                    mtmd_helper_init_opt_default());
    Bitmap bitmap(wrapper.bitmap);
    if (wrapper.video_ctx || !bitmap || mtmd_bitmap_is_audio(bitmap.get())) throw std::runtime_error("The image could not be decoded.");
    if (mtmd_bitmap_get_nx(bitmap.get()) > kMaxImageSide || mtmd_bitmap_get_ny(bitmap.get()) > kMaxImageSide)
        throw std::runtime_error("The prepared image exceeds the supported size.");
    return bitmap;
}

VisionContext &attached(Engine &engine) {
    if (!engine.vision) throw std::runtime_error("No vision projector is attached to the loaded model.");
    return *engine.vision;
}

ImagePrompt tokenize_parts(Engine &engine, const std::vector<PromptPart> &parts, const std::vector<std::string> &images) {
    auto &vision = attached(engine);
    std::vector<Bitmap> bitmaps;
    for (const auto &png : images) bitmaps.push_back(decode_image(vision, png));
    std::deque<mtmd_input_text> texts;
    std::vector<mtmd_input_part> slots(parts.size());
    size_t next_image = 0;
    for (size_t index = 0; index < parts.size(); ++index) {
        slots[index] = mtmd_input_part{};
        if (parts[index].image) { slots[index].bitmap = bitmaps.at(next_image++).get(); continue; }
        texts.push_back({parts[index].text.data(), parts[index].text.size(), false, parts[index].parse_special});
        slots[index].text = &texts.back();
    }
    std::vector<const mtmd_input_part *> pointers;
    for (const auto &slot : slots) pointers.push_back(&slot);
    ImagePrompt prompt;
    prompt.chunks.reset(mtmd_input_chunks_init());
    const int status = mtmd_tokenize_from_parts(vision.context, prompt.chunks.get(), pointers.data(), pointers.size(), true);
    if (status != 0) throw std::runtime_error("The image could not be prepared for the model (code " + std::to_string(status) + ").");
    const size_t count = mtmd_input_chunks_size(prompt.chunks.get());
    for (size_t index = 0; index < count; ++index) {
        const auto *chunk = mtmd_input_chunks_get(prompt.chunks.get(), index);
        if (mtmd_input_chunk_get_type(chunk) == MTMD_INPUT_CHUNK_TYPE_AUDIO) throw std::runtime_error("Audio input is not supported.");
        if (mtmd_input_chunk_get_type(chunk) != MTMD_INPUT_CHUNK_TYPE_IMAGE) continue;
        const size_t tokens = mtmd_input_chunk_get_n_tokens(chunk);
        check_image_tokens(tokens, static_cast<size_t>(vision.max_image_tokens));
        prompt.image_tokens += tokens;
    }
    prompt.tokens = mtmd_helper_get_n_tokens(prompt.chunks.get());
    prompt.positions = mtmd_helper_get_n_pos(prompt.chunks.get());
    return prompt;
}
}  // namespace

ImagePrompt tokenize_image_prompt(Engine &engine, const std::vector<PromptPiece> &pieces, const std::vector<std::string> &images) {
    const auto &controls = cached_controls(engine);
    return tokenize_parts(engine, split_image_parts(pieces, controls.user_defined, images.size()), images);
}

size_t count_image_tokens(Engine &engine, const std::string &image) {
    return tokenize_parts(engine, {PromptPart{std::string(), false, true}}, {image}).tokens;
}
