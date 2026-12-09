#include "speculative-draft.hpp"
#include "grammar-after-sampling.hpp"
#include "grammar-drafter.hpp"

std::vector<llama_token> speculative_draft(llama_sampler *sampler, const llama_vocab *vocab, DraftSelector &selector,
                                           const std::vector<llama_token> &fed, llama_token first, int cap) {
    llama_sampler *grammar = grammar_stage(sampler);  // the grammar sampler's state already includes `first`
    if (!grammar) return selector.propose(fed, first, cap);
    std::vector<llama_token> draft = grammar_forced_run(grammar, grammar_vocab(vocab), cap);
    if (draft.empty()) return selector.propose(fed, first, cap);
    if (static_cast<int>(draft.size()) >= cap) return draft;
    // The selector continues after the forced run: its context is fed, first, then all forced tokens but the last,
    // and its "first" is the last forced token.
    std::vector<llama_token> context = fed;
    context.push_back(first);
    context.insert(context.end(), draft.begin(), draft.end() - 1);
    const std::vector<llama_token> tail = selector.propose(context, draft.back(), cap - static_cast<int>(draft.size()));
    draft.insert(draft.end(), tail.begin(), tail.end());
    return draft;
}
