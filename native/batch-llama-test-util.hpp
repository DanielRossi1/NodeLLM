#pragma once
// Shared pieces of batch-llama-tests.cpp: model setup, prompts, the single-sequence greedy reference and a test sink.
#include "slot-run.hpp"
#include <llama.h>
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdio>
#include <stdexcept>
#include <string>
#include <vector>

constexpr int kThreads = 4;
constexpr int kBatch = 256;

inline std::vector<llama_token> tokenize_text(const llama_vocab *vocab, const std::string &text, bool add_special = true) {
    std::vector<llama_token> tokens(text.size() + 8);
    const int count = llama_tokenize(vocab, text.data(), static_cast<int32_t>(text.size()), tokens.data(),
                                     static_cast<int32_t>(tokens.size()), add_special, false);
    if (count < 1) throw std::runtime_error("tokenize failed");
    tokens.resize(static_cast<size_t>(count));
    return tokens;
}

/** The app's context options (engine-memory.cpp context_params) for a resident F16 load. */
inline llama_context_params app_params(int n_ctx) {
    auto params = llama_context_default_params();
    params.n_ctx = static_cast<uint32_t>(n_ctx); params.n_batch = kBatch; params.n_ubatch = kBatch;
    params.swa_full = false; params.n_outputs_max = 5; params.n_rs_seq = 4;
    params.n_threads = params.n_threads_batch = kThreads;
    params.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED; // as apply_parallel_params: lanes need row-invariant fused attention
    return params;
}

inline Sampler greedy() {
    Sampler chain(llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    llama_sampler_chain_add(chain.get(), llama_sampler_init_greedy());
    return chain;
}

/** Greedy tokens of one prompt alone in a fresh single-sequence context, with the top-1/top-2 logit gap of each step. */
struct Reference { std::vector<llama_token> tokens; std::vector<float> gaps; };

inline Reference reference_run(llama_model *model, const std::vector<llama_token> &prompt, int maximum) {
    std::unique_ptr<llama_context, decltype(&llama_free)> context(llama_init_from_model(model, app_params(2048)), llama_free);
    if (!context) throw std::runtime_error("reference context");
    const auto *vocab = llama_model_get_vocab(model);
    auto tokens = prompt;
    for (size_t offset = 0; offset < tokens.size(); offset += kBatch) {
        const int count = static_cast<int>(std::min<size_t>(kBatch, tokens.size() - offset));
        if (llama_decode(context.get(), llama_batch_get_one(tokens.data() + offset, count))) throw std::runtime_error("reference prefill");
    }
    Reference result;
    const int vocab_size = llama_vocab_n_tokens(vocab);
    for (int step = 0; step < maximum; ++step) {
        const float *logits = llama_get_logits_ith(context.get(), -1);
        int best = 0;
        for (int i = 1; i < vocab_size; ++i) if (logits[i] > logits[best]) best = i;
        float second = -1e30f;
        for (int i = 0; i < vocab_size; ++i) if (i != best) second = std::max(second, logits[i]);
        result.gaps.push_back(logits[best] - second);
        llama_token token = best;
        if (llama_vocab_is_eog(vocab, token)) break;
        result.tokens.push_back(token);
        if (step + 1 < maximum && llama_decode(context.get(), llama_batch_get_one(&token, 1))) throw std::runtime_error("reference decode");
    }
    return result;
}

/**
 * Rounding of batched decoding, measured on llama.cpp alone: `a` and `b` decoded greedily in lockstep on sequences 0
 * and 1 of `parallel`, against `a` alone in a single-sequence context. Returns the largest absolute logit difference
 * of `a` over `steps` decode steps; a lane may pick another token only where the top-2 gap is below twice this.
 */
inline float batched_logit_error(llama_model *model, llama_context *parallel, const std::vector<llama_token> &a,
                                 const std::vector<llama_token> &b, int steps) {
    std::unique_ptr<llama_context, decltype(&llama_free)> single(llama_init_from_model(model, app_params(2048)), llama_free);
    const int vocab_size = llama_vocab_n_tokens(llama_model_get_vocab(model));
    llama_batch batch = llama_batch_init(512, 0, 1);
    auto add = [&](llama_token token, llama_pos pos, llama_seq_id seq, bool output) {
        const int k = batch.n_tokens++;
        batch.token[k] = token; batch.pos[k] = pos; batch.n_seq_id[k] = 1; batch.seq_id[k][0] = seq; batch.logits[k] = output;
    };
    auto argmax = [&](const float *logits) { int best = 0; for (int i = 1; i < vocab_size; ++i) if (logits[i] > logits[best]) best = i; return best; };
    batch.n_tokens = 0;
    for (size_t i = 0; i < a.size(); ++i) add(a[i], static_cast<llama_pos>(i), 0, i + 1 == a.size());
    int row_a = batch.n_tokens - 1;
    for (size_t i = 0; i < b.size(); ++i) add(b[i], static_cast<llama_pos>(i), 1, i + 1 == b.size());
    int row_b = batch.n_tokens - 1;
    std::vector<llama_token> first(a);
    if (llama_decode(parallel, batch) || llama_decode(single.get(), llama_batch_get_one(first.data(), static_cast<int32_t>(first.size()))))
        throw std::runtime_error("error probe prefill");
    float error = 0;
    llama_pos pos_a = static_cast<llama_pos>(a.size()), pos_b = static_cast<llama_pos>(b.size());
    for (int step = 0; step < steps; ++step) {
        const float *lane = llama_get_logits_ith(parallel, row_a), *alone = llama_get_logits_ith(single.get(), -1);
        for (int i = 0; i < vocab_size; ++i) error = std::max(error, std::fabs(lane[i] - alone[i]));
        llama_token next_a = argmax(alone), next_b = argmax(llama_get_logits_ith(parallel, row_b));
        batch.n_tokens = 0; add(next_a, pos_a++, 0, true); add(next_b, pos_b++, 1, true); row_a = 0; row_b = 1;
        if (llama_decode(single.get(), llama_batch_get_one(&next_a, 1)) || llama_decode(parallel, batch)) throw std::runtime_error("error probe decode");
    }
    llama_batch_free(batch);
    llama_memory_clear(llama_get_memory(parallel), true);
    return error;
}

/** Collects the emitted bytes; cancels after `cancel_after` pieces (0 = never) and counts the pieces. */
class TestSink : public SlotSink {
public:
    explicit TestSink(int cancel_after = 0) : cancel_after_(cancel_after) {}
    bool cancelled() override { return cancel_after_ > 0 && pieces >= cancel_after_; }
    bool emit(const char *data, size_t size) override { text.append(data, size); ++pieces; return true; }
    std::string text;
    std::atomic<int> pieces{0};
private:
    int cancel_after_;
};

inline std::string pieces_of(const llama_vocab *vocab, const std::vector<llama_token> &tokens) {
    std::string text;
    char buffer[256];
    for (const auto token : tokens) {
        const int count = llama_token_to_piece(vocab, token, buffer, sizeof(buffer), 0, true);
        if (count > 0) text.append(buffer, static_cast<size_t>(count));
    }
    return text;
}

/**
 * True when `text` equals the reference, or differs first where the reference's top-2 logit gap is below `tie`
 * (batched and single decodes may round differently; such a divergence is a near-tie, not a lane mix-up).
 */
inline bool same_or_near_tie(const llama_vocab *vocab, const Reference &reference, const std::string &text, float tie, const char *name) {
    if (text == pieces_of(vocab, reference.tokens)) return true;
    for (size_t step = 0; step < reference.tokens.size(); ++step) {
        const std::vector<llama_token> prefix(reference.tokens.begin(), reference.tokens.begin() + static_cast<long>(step + 1));
        const auto expected = pieces_of(vocab, prefix);
        if (text.compare(0, expected.size(), expected) == 0) continue;
        const bool tie_ok = reference.gaps[step] < tie;
        std::printf("%s: diverges at step %zu, reference gap %.5f (%s)\n", name, step, reference.gaps[step], tie_ok ? "near-tie" : "NOT a tie");
        return tie_ok;
    }
    std::printf("%s: diverges after the reference ended\n", name);
    return false;
}
