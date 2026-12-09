#include "speculative-accept.hpp"
#include "sampling-direct.hpp"

AcceptOutcome accept_draft(llama_sampler *sampler, llama_context *context, const llama_vocab *vocab,
                           const std::vector<llama_token> &draft, AcceptRule rule) {
    AcceptOutcome outcome;
    const int32_t vocabulary = llama_vocab_n_tokens(vocab);
    for (; outcome.kept < draft.size(); ++outcome.kept) {
        const llama_token candidate = draft[outcome.kept];
        const auto row = static_cast<int32_t>(outcome.kept);
        if (!llama_vocab_is_eog(vocab, candidate) &&
            judge_accepts(llama_get_logits_ith(context, row), vocabulary, candidate, rule.temperature, rule.policy)) {
            llama_sampler_accept(sampler, candidate);  // keeps repetition and grammar history aligned with the output
            ++outcome.relaxed;
            continue;
        }
        const llama_token drawn = sample_token(sampler, context, row);
        if (drawn != candidate || llama_vocab_is_eog(vocab, drawn)) {
            outcome.pending = true;
            outcome.token = drawn;
            break;
        }
    }
    return outcome;
}
