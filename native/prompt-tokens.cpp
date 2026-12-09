#include "prompt-tokens.hpp"
#include "prompt-controls.hpp"
#include <algorithm>
#include <cstdint>
#include <stdexcept>

static std::vector<llama_token> tokenize_fragment(const llama_vocab *vocab, std::string_view text,
                                                  bool add_special, bool parse_special) {
    // One pass: UTF-8 text never yields more tokens than bytes (plus the special ones), so this buffer almost always
    // fits; a negative result is the exact size needed and the call is repeated once.
    std::vector<llama_token> out(std::min<size_t>(text.size() + 8, INT32_MAX));
    auto run = [&] { return llama_tokenize(vocab, text.data(), static_cast<int32_t>(text.size()), out.data(),
                                           static_cast<int32_t>(out.size()), add_special, parse_special); };
    int32_t count = run();
    if (count == INT32_MIN) throw std::runtime_error("Tokenization size failed");
    if (count < 0) {
        out.resize(static_cast<size_t>(-static_cast<int64_t>(count)));
        count = run();
        if (count != static_cast<int32_t>(out.size())) throw std::runtime_error("Tokenization failed");
    }
    out.resize(static_cast<size_t>(count));
    return out;
}

MeasuredPrompt measure_prompt(Engine &engine, const std::vector<std::string> &roles,
                              const std::vector<std::string> &contents,
                              const std::string &tools_json, bool thinking) {
    const auto &controls = cached_controls(engine);
    auto rendered = engine.prompt_template->render_pieces(roles, contents, tools_json, thinking,
        [&engine]() -> const PromptControls & { return cached_controls(engine); });
    const auto *vocab = llama_model_get_vocab(engine.model.get());
    auto tokens = encode_pieces<llama_token>(rendered.pieces, controls.user_defined,
        [vocab](std::string_view text, bool parse_special, bool add_special) {
            return tokenize_fragment(vocab, text, add_special, parse_special);
        });
    if (tokens.empty()) throw std::runtime_error("Tokenization produced no prompt tokens");
    return {std::move(rendered.text), std::move(tokens), rendered.fallback};
}

std::vector<llama_token> tokenize_untrusted(Engine &engine, const std::string &text, bool add_special) {
    const auto &controls = cached_controls(engine);
    const auto *vocab = llama_model_get_vocab(engine.model.get());
    return encode_pieces<llama_token>({PromptPiece{text, false}}, controls.user_defined,
        [vocab, add_special](std::string_view fragment, bool parse_special, bool first) {
            return tokenize_fragment(vocab, fragment, add_special && first, parse_special);
        });
}

std::string detokenize_visible(const Engine &engine, const std::vector<llama_token> &tokens) {
    const auto *vocab = llama_model_get_vocab(engine.model.get());
    const int32_t limit = llama_vocab_n_tokens(vocab);
    for (const auto token : tokens)
        if (token < 0 || token >= limit) throw std::runtime_error("Token id outside the vocabulary");
    const auto count = static_cast<int32_t>(tokens.size());
    char probe[1]; // size query: a zero-length buffer writes nothing and returns the negated byte count
    const int32_t size = -llama_detokenize(vocab, tokens.data(), count, probe, 0, false, false);
    std::string text(static_cast<size_t>(size < 0 ? 0 : size), '\0');
    if (!text.empty() && llama_detokenize(vocab, tokens.data(), count, text.data(),
            static_cast<int32_t>(text.size()), false, false) != static_cast<int32_t>(text.size()))
        throw std::runtime_error("Detokenization failed");
    return text;
}
