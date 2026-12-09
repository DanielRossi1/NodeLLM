// Grammar-after-sampling order of llama.cpp common/sampling.cpp (common_sampler_sample with grammar_first = false, and the
// token check in the same function). Adapted from llama.cpp, MIT License, Copyright (c) 2023-2026 The ggml authors.
#include "grammar-after-sampling.hpp"
#include <algorithm>
#include <cmath>
#include <cstring>
#include <stdexcept>

namespace {
struct State {
    Sampler chain;
    Sampler grammar;
    std::vector<llama_token_data> candidates; // logits before the chain, restored before a resampling pass
};
State &state(const llama_sampler *sampler) { return *static_cast<State *>(sampler->ctx); }
const char *name(const llama_sampler *) { return "nodellm-grammar-after-sampling"; }

// The grammar sets a masked candidate to -infinity, so one candidate array tests a single token.
bool allows(llama_sampler *grammar, llama_token token) {
    llama_token_data value{token, 0, 0};
    llama_token_data_array single{&value, 1, -1, false};
    llama_sampler_apply(grammar, &single);
    return std::isfinite(value.logit);
}

bool any_finite(const llama_token_data_array *candidates) {
    return std::any_of(candidates->data, candidates->data + candidates->size,
                       [](const llama_token_data &value) { return std::isfinite(value.logit); });
}

[[noreturn]] void no_valid_token() { throw std::runtime_error("Structured output has no valid next token"); }

void apply(llama_sampler *sampler, llama_token_data_array *candidates) {
    auto &owned = state(sampler);
    if (!candidates || !candidates->data || candidates->size == 0) no_valid_token();
    for (size_t index = 0; index < candidates->size; ++index) {
        const auto logit = candidates->data[index].logit;
        if (std::isnan(logit) || logit == INFINITY) throw std::runtime_error("Invalid logits during structured output");
    }
    owned.candidates.assign(candidates->data, candidates->data + candidates->size);
    llama_sampler_apply(owned.chain.get(), candidates);
    if (candidates->selected >= 0 && allows(owned.grammar.get(), candidates->data[candidates->selected].id)) return;
    // Rejected: restore the original logits, mask every candidate with the grammar, then sample through the chain again.
    std::copy(owned.candidates.begin(), owned.candidates.end(), candidates->data);
    candidates->size = owned.candidates.size();
    candidates->sorted = false;
    candidates->selected = -1;
    llama_sampler_apply(owned.grammar.get(), candidates);
    if (!any_finite(candidates)) no_valid_token();
    llama_sampler_apply(owned.chain.get(), candidates);
    if (candidates->selected < 0 || !std::isfinite(candidates->data[candidates->selected].logit)) no_valid_token();
}

// Also used for forced tokens (reasoning closure) that never went through apply: they must still satisfy the grammar.
void accept(llama_sampler *sampler, llama_token token) {
    auto &owned = state(sampler);
    if (!allows(owned.grammar.get(), token)) no_valid_token();
    llama_sampler_accept(owned.grammar.get(), token);
    llama_sampler_accept(owned.chain.get(), token);
}

void reset(llama_sampler *sampler) {
    llama_sampler_reset(state(sampler).chain.get());
    llama_sampler_reset(state(sampler).grammar.get());
}

llama_sampler *clone(const llama_sampler *sampler) {
    const auto &owned = state(sampler);
    return grammar_after_sampling(Sampler(llama_sampler_clone(owned.chain.get()), llama_sampler_free),
                                  Sampler(llama_sampler_clone(owned.grammar.get()), llama_sampler_free)).release();
}

void release(llama_sampler *sampler) { delete static_cast<State *>(sampler->ctx); }
}

llama_sampler *grammar_stage(llama_sampler *sampler) {
    if (!sampler || std::strcmp(llama_sampler_name(sampler), "nodellm-grammar-after-sampling") != 0) return nullptr;
    return state(sampler).grammar.get();
}

Sampler grammar_after_sampling(Sampler chain, Sampler grammar) {
    if (!chain || !grammar) throw std::runtime_error("Structured output sampler missing");
    static llama_sampler_i interface = [] {
        llama_sampler_i value{};
        value.name = name; value.apply = apply; value.accept = accept;
        value.reset = reset; value.clone = clone; value.free = release;
        return value;
    }();
    auto owned = std::make_unique<State>(State{std::move(chain), std::move(grammar), {}});
    Sampler sampler(llama_sampler_init(&interface, owned.get()), llama_sampler_free);
    if (!sampler) throw std::runtime_error("Unable to allocate structured output sampler");
    owned.release();
    return sampler;
}
