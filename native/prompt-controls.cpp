#include "prompt-controls.hpp"
#include <array>
#include <stdexcept>

static std::string piece_text(const llama_vocab *vocab, llama_token id) {
    std::array<char, 256> small{};
    int length = llama_token_to_piece(vocab, id, small.data(), small.size(), 0, true);
    if (length >= 0) return std::string(small.data(), static_cast<size_t>(length));
    std::string large(static_cast<size_t>(-length), '\0');
    length = llama_token_to_piece(vocab, id, large.data(), large.size(), 0, true);
    if (length < 0) throw std::runtime_error("Vocabulary text unavailable for a control token");
    large.resize(static_cast<size_t>(length));
    return large;
}

static PromptControls vocabulary_controls(const llama_vocab *vocab) {
    PromptControls controls;
    const auto count = llama_vocab_n_tokens(vocab);
    for (llama_token id = 0; id < count; ++id) {
        const auto attributes = static_cast<uint32_t>(llama_vocab_get_attr(vocab, id));
        const bool user_defined = (attributes & LLAMA_TOKEN_ATTR_USER_DEFINED) != 0;
        if (!user_defined && (attributes & LLAMA_TOKEN_ATTR_CONTROL) == 0) continue;
        auto text = piece_text(vocab, id);
        if (!splittable_marker(text)) continue;
        if (user_defined) controls.user_defined.push_back(text);
        controls.all.push_back(std::move(text));
    }
    return controls;
}

const PromptControls &cached_controls(Engine &engine) {
    if (!engine.controls_ready) {
        engine.controls = vocabulary_controls(llama_model_get_vocab(engine.model.get()));
        engine.controls_ready = true;
    }
    return engine.controls;
}
