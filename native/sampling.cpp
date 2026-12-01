#include "sampling.hpp"
#include "sampling-options.hpp"
#include "visual-grammar.hpp"
#include "grammar-after-sampling.hpp"
#include "structured-grammar.hpp"
#include "tool-call-block.hpp"
#include "llama-log.hpp"
#include <cmath>
#include <stdexcept>

// Tokenizes with special tokens parsed, so a special token such as <tool_call> is one id; no BOS is added.
static std::vector<int32_t> tokenize_special(const llama_vocab *vocab, const std::string &text) {
    std::vector<llama_token> tokens(text.size() + 8);
    int32_t count = llama_tokenize(vocab, text.data(), static_cast<int32_t>(text.size()), tokens.data(), static_cast<int32_t>(tokens.size()), false, true);
    if (count < 0) {
        tokens.resize(static_cast<size_t>(-count));
        count = llama_tokenize(vocab, text.data(), static_cast<int32_t>(text.size()), tokens.data(), static_cast<int32_t>(tokens.size()), false, true);
    }
    if (count < 0) throw std::runtime_error("Unable to tokenize the tool call opening");
    tokens.resize(static_cast<size_t>(count));
    return tokens;
}

Sampler make_sampler(const llama_vocab *vocab, float temperature, float top_p, const SamplingOptions &options) {
    if (!std::isfinite(temperature) || temperature < 0 || temperature > 2 || !std::isfinite(top_p) || top_p <= 0 || top_p > 1 ||
        options.top_k < 0 || options.top_k > 10000 || !std::isfinite(options.min_p) || options.min_p < 0 || options.min_p > 1 ||
        !std::isfinite(options.repeat_penalty) || options.repeat_penalty < 0.1f || options.repeat_penalty > 2 ||
        options.repeat_last_n < 0 || options.repeat_last_n > 8192 || options.visual_format < 0 || options.visual_format > 2 ||
        options.structured_grammar.size() > 65536 || (options.visual_format != 0 && !options.structured_grammar.empty()))
        throw std::runtime_error("Invalid sampling options");
    validate_penalties(options);
    Sampler sampler(llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    if (!sampler) throw std::runtime_error("Unable to allocate sampler");
    // First in the chain: the ban is a -infinity logit, so no later stage can bring the banned opening back.
    if (!options.blocked_tool_opening.empty()) {
        const auto biases = tool_call_biases_all(options.blocked_tool_opening, [vocab](const std::string &text) { return tokenize_special(vocab, text); });
        if (biases.empty()) {
            record_native_log("Tool call block skipped: no blocked opening is a single token");
        } else {
            record_native_log("Tool call block applied: " + std::to_string(biases.size()) + " single-token opening(s), first id " + std::to_string(biases[0].token));
            std::vector<llama_logit_bias> native;
            for (const auto &bias : biases) native.push_back(llama_logit_bias{bias.token, bias.bias});
            llama_sampler_chain_add(sampler.get(), llama_sampler_init_logit_bias(llama_vocab_n_tokens(vocab), static_cast<int32_t>(native.size()), native.data()));
        }
    }
    // Applied after the chain (grammar_after_sampling): only the sampled token is checked, so the full vocabulary is masked only on rejection.
    Sampler grammar(nullptr, llama_sampler_free);
    if (options.visual_format != 0) grammar = make_visual_grammar(vocab, options.visual_format, options.prefilled_reasoning);
    else if (!options.structured_grammar.empty()) grammar = make_structured_grammar(vocab, options.structured_grammar, options.prefilled_reasoning);
    // Order follows llama.cpp common sampling: penalties, then DRY, then truncation and temperature.
    // Repetition history contains generated tokens, accepted by llama_sampler_sample.
    const bool penalized = options.repeat_penalty != 1 || options.presence_penalty != 0 || options.frequency_penalty != 0;
    if (penalized && options.repeat_last_n > 0)
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), options.repeat_last_n,
            options.repeat_penalty, options.frequency_penalty, options.presence_penalty));
    if (options.dry_multiplier != 0 && options.dry_penalty_last_n != 0) {
        std::vector<const char *> breakers;
        for (const auto &breaker : options.dry_sequence_breakers) breakers.push_back(breaker.c_str());
        // llama copies the breakers into its tokenized table during init, so the local vector only needs to live for this call.
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_dry(vocab, options.dry_multiplier, options.dry_base,
            options.dry_allowed_length, options.dry_penalty_last_n, breakers.data(), breakers.size()));
    }
    if (temperature == 0) llama_sampler_chain_add(sampler.get(), llama_sampler_init_greedy());
    else {
        if (options.top_k > 0) llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_k(options.top_k));
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_p(top_p, 1));
        if (options.min_p > 0) llama_sampler_chain_add(sampler.get(), llama_sampler_init_min_p(options.min_p, 1));
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_dist(options.seed));
    }
    if (!grammar) return sampler;
    return grammar_after_sampling(std::move(sampler), std::move(grammar));
}
