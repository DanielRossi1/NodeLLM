#include "grammar-drafter.hpp"
#include <cmath>
#include <memory>
#include <string>

namespace {
using Sampler = std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)>;
constexpr int kWalkChars = 16;  // forced characters walked per draft step
constexpr size_t kMinForced = 2;  // a draft needs at least this many forced characters

Sampler clone_of(llama_sampler *sampler) { return Sampler(llama_sampler_clone(sampler), llama_sampler_free); }

// Single-token test: the grammar's verdict on one token, nothing committed.
bool allows(llama_sampler *grammar, llama_token token) {
    llama_token_data value{token, 0.0f, 0.0f};
    llama_token_data_array single{&value, 1, -1, false};
    llama_sampler_apply(grammar, &single);
    return std::isfinite(value.logit);
}

// Forced characters from the state of `grammar`, walked with one-byte tokens; commits them into `grammar`.
std::string walk_forced(llama_sampler *grammar, const GrammarVocab &table) {
    std::string forced;
    std::vector<llama_token_data> candidates;
    while (static_cast<int>(forced.size()) < kWalkChars) {
        candidates.clear();
        for (const auto &entry : table.single) candidates.push_back({entry.second, 0.0f, 0.0f});
        llama_token_data_array array{candidates.data(), candidates.size(), -1, false};
        llama_sampler_apply(grammar, &array);
        int allowed = 0;
        size_t index = 0;
        for (size_t i = 0; i < candidates.size(); ++i)
            if (std::isfinite(candidates[i].logit)) { ++allowed; index = i; }
        if (allowed != 1) break;  // none, or several characters: nothing forced
        llama_sampler_accept(grammar, table.single[index].second);
        forced.push_back(table.single[index].first);
    }
    return forced;
}
}  // namespace

std::vector<llama_token> grammar_forced_run(llama_sampler *grammar, const GrammarVocab &table, int cap) {
    std::vector<llama_token> run;
    if (!grammar) return run;
    Sampler state = clone_of(grammar);  // advanced by each drafted token; the caller's grammar is untouched
    while (static_cast<int>(run.size()) < cap) {
        Sampler walk = clone_of(state.get());  // the walk commits characters: keep `state` at the last drafted token
        const std::string forced = walk_forced(walk.get(), table);
        if (forced.size() < kMinForced) break;
        const llama_token token = table.longest_prefix(forced);
        if (token < 0 || !allows(state.get(), token)) break;
        llama_sampler_accept(state.get(), token);
        run.push_back(token);
    }
    return run;
}
