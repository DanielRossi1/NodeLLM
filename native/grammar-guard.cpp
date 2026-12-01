#include "grammar-guard.hpp"
#include <algorithm>
#include <cmath>
#include <stdexcept>

namespace {
struct State { Sampler grammar; };
State &state(const llama_sampler *sampler) { return *static_cast<State *>(sampler->ctx); }
const char *name(const llama_sampler *) { return "nodellm-checked-grammar"; }
void apply(llama_sampler *sampler, llama_token_data_array *candidates) {
    if (!candidates || !candidates->data || candidates->size == 0)
        throw std::runtime_error("Structured output has no valid next token");
    for (size_t index = 0; index < candidates->size; ++index) {
        const auto logit = candidates->data[index].logit;
        if (std::isnan(logit) || logit == INFINITY) throw std::runtime_error("Invalid logits during structured output");
    }
    llama_sampler_apply(state(sampler).grammar.get(), candidates);
    if (!std::any_of(candidates->data, candidates->data + candidates->size,
                    [](const llama_token_data &value) { return std::isfinite(value.logit); }))
        throw std::runtime_error("Structured output has no valid next token");
}
void accept(llama_sampler *sampler, llama_token token) {
    llama_token_data value{token, 0, 0};
    llama_token_data_array candidate{&value, 1, -1, false};
    // Validate forced reasoning-close tokens too, before upstream grammar's assertion-based accept.
    apply(sampler, &candidate);
    llama_sampler_accept(state(sampler).grammar.get(), token);
}
void reset(llama_sampler *sampler) { llama_sampler_reset(state(sampler).grammar.get()); }
llama_sampler *clone(const llama_sampler *sampler) {
    Sampler grammar(llama_sampler_clone(state(sampler).grammar.get()), llama_sampler_free);
    return guarded_grammar(std::move(grammar)).release();
}
void release(llama_sampler *sampler) { delete static_cast<State *>(sampler->ctx); }
}

Sampler guarded_grammar(Sampler grammar) {
    if (!grammar) throw std::runtime_error("Structured output grammar missing");
    static llama_sampler_i interface = [] {
        llama_sampler_i value{};
        value.name = name; value.apply = apply; value.accept = accept;
        value.reset = reset; value.clone = clone; value.free = release;
        return value;
    }();
    auto owned = std::make_unique<State>(State{std::move(grammar)});
    Sampler sampler(llama_sampler_init(&interface, owned.get()), llama_sampler_free);
    if (!sampler) throw std::runtime_error("Unable to allocate structured output guard");
    owned.release();
    return sampler;
}
