#include "answer-loop.hpp"
#include "speculative-decoder.hpp"
#include "positioned-decode.hpp"
#include "token-piece.hpp"
#include "reasoning-budget.hpp"
#include "loop-guard.hpp"
#include "token-span-guard.hpp"
#include "kv-growth-guard.hpp"
#include "request-runtime.hpp"
#include <algorithm>
#include <cstring>

int run_answer(const AnswerSetup &setup) {
    auto &engine = setup.engine;
    auto *context = setup.context;
    auto &stats = setup.stats;
    const auto &options = setup.request.sampling;
    const int maximum_tokens = setup.request.maximum_tokens;
    const auto *vocab = llama_model_get_vocab(engine.model.get());
    ReasoningBudget reasoning(setup.prompt, options.reasoning_budget);
    auto sampling = options; sampling.prefilled_reasoning = reasoning.inside();
    auto sampler = make_sampler(vocab, setup.request.temperature, setup.request.top_p, sampling);
    TokenPiece piece(vocab);
    SpeculativeDecoder speculative(context, engine.streamed.get(), engine.cache.tokens, NgramDraftConfig{});
    speculative.set_positions(setup.positions);
    speculative.set_history(engine.histories.of(setup.owner, setup.prompt_tokens + maximum_tokens)); // per-owner corpus: never shared across users
    LoopGuard loop; TokenSpanGuard spans; bool closing_due = false; KvGrowthGuard growth(kv_bytes_per_token(context));
    for (int generated = 0; generated < maximum_tokens; ++generated) {
        if (setup.io.cancelled()) return kAnswerSilent;
        setup.runtime.after_token();
        if (!growth.allows(1)) return 4; // KV cannot grow without risking the low-memory killer
        // Drafts verified in one batch (speculative-decoder.hpp); capped to the reasoning budget left, off for expert-mapped weights and while </think> is pending.
        const bool draft = setup.speculation && !closing_due && speculation_allowed(engine.streamed && !engine.streamed->streams_blocks(), engine.gpu);
        const auto next = speculative.next(sampler.get(), vocab, draft, std::min(maximum_tokens - generated, reasoning.left()));
        auto token = next.token;
        if (llama_vocab_is_eog(vocab, token)) return 0;
        piece.decode(token);
        if (!setup.io.emit(piece.data(), piece.size())) return kAnswerSilent;
        ++stats.completion_tokens;
        if (!next.fed && generated + 1 < maximum_tokens) speculative.decode_plain(token);
        if (reasoning.inside()) ++stats.reasoning_tokens;
        const bool spent = reasoning.observe(piece.data(), piece.size());
        const bool looping = options.reasoning_budget > 0 && (loop.observe(piece.data(), piece.size()) | spans.observe(token));
        if (looping && !reasoning.inside()) return 3; // repetition = 3
        closing_due = (closing_due || spent || looping) && reasoning.inside();
        if (!closing_due || speculative.has_buffered() || reasoning.defer()) continue;
        closing_due = false;
        // Budget spent or a loop inside <think>: close it in the KV cache and the sampler history, then let the model answer.
        auto closing = reasoning.closing_tokens(vocab);
        if (!ReasoningBudget::closing_fits(generated, maximum_tokens, closing.size())) continue;
        reasoning.close(); loop.reset(); spans.reset();
        if (!setup.io.emit(ReasoningBudget::closing, std::strlen(ReasoningBudget::closing))) return kAnswerSilent;
        for (const auto value : closing) llama_sampler_accept(sampler.get(), value);
        if (decode_tokens(context, engine.streamed.get(), closing.data(), static_cast<int32_t>(closing.size()), setup.positions))
            throw std::runtime_error("Reasoning close decode failed");
        engine.cache.tokens.insert(engine.cache.tokens.end(), closing.begin(), closing.end());
        generated += static_cast<int>(closing.size()); stats.completion_tokens += static_cast<int>(closing.size());
    }
    return 1;
}
