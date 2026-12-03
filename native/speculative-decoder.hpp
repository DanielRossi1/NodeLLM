#pragma once
// Speculative decoding. DraftSelector (draft-selector.hpp) picks the draft: suffix lookup over the context and the
// user's earlier conversations (suffix-index.hpp), or the draft source bound to the context (context-drafter.hpp:
// the MTP head, mtp-draft.hpp) when the lookup is not confident, cut to the length the batch cost curve favours. Decode is memory-bound: verifying 4 tokens in one
// batch costs about 1.1x one token on the SM-A528B, so every accepted draft token is almost free. Sampling stays exact:
// a draft token is kept only when the app's own sampler chain draws that very token at that position, so grammar,
// temperature and penalties see the same sequence as plain decoding. Rejected tokens are rolled back: attention KV by
// position, recurrent state (hybrid models such as Qwen3.5) from a PARTIAL_ONLY snapshot taken before the batch.
#include "llama.h"
#include "context-drafter.hpp"
#include "ngram-draft.hpp"
#include "draft-selector.hpp"
#include <chrono>
#include <cstdint>
#include <deque>
#include <memory>
#include <vector>

class StreamedWeights;

// Per-decoder diagnostics: accepted-length histogram (index = tokens accepted in one verify batch) and time split.
struct SpeculativeStats {
    std::vector<int> accepted_histogram = std::vector<int>(33, 0);
    double draft_ms = 0, verify_ms = 0, rollback_ms = 0;
    int batches = 0, empty_drafts = 0;
};

struct SpeculativeToken {
    llama_token token;
    bool fed;  // already decoded into the context (the caller must not decode it again)
};

class SpeculativeDecoder {
public:
    // `fed` mirrors the tokens in the context (engine.cache.tokens); it is updated for every decode done here.
    SpeculativeDecoder(llama_context *context, StreamedWeights *weights, std::vector<llama_token> &fed, NgramDraftConfig config);

    // Next token as llama_sampler_sample(sampler, context, -1) would draw it; drafts only when `allow_draft`.
    SpeculativeToken next(llama_sampler *sampler, const llama_vocab *vocab, bool allow_draft);

    ~SpeculativeDecoder();  // logs "speculative drafted=… accepted=…" when anything was drafted

    // Per-user corpus of earlier conversations for suffix drafts; must outlive the decoder and be set before next().
    void set_history(SuffixIndex *history) { history_ = history; }

    // Tokens drafted and accepted since construction (diagnostics).
    int drafted() const { return drafted_; }
    int accepted() const { return accepted_; }
    const SpeculativeStats &stats() const { return stats_; }

private:
    bool verify_batch(llama_token first, const std::vector<llama_token> &draft);
    void rollback(size_t batch_start, size_t keep);
    bool native_rollback(size_t drafted) const;  // recurrent state snapshots cover `drafted` rejected tokens

    llama_context *context_;
    StreamedWeights *weights_;
    std::vector<llama_token> &fed_;
    NgramDraftConfig config_;
    SuffixIndex *history_ = nullptr;
    std::unique_ptr<DraftSelector> selector_;
    ContextDrafter *drafter_;  // bound draft source (MTP), nullptr when none; preferred over n-gram lookup
    bool recurrent_;
    std::deque<llama_token> ready_;  // accepted and fed, not yet handed out
    bool has_pending_ = false;
    llama_token pending_ = 0;        // sampled, not fed (correction or bonus token)
    std::vector<uint8_t> snapshot_;
    int drafted_ = 0, accepted_ = 0;
    double plain_ms_ = 0;                                        // smoothed plain step, from the gaps between plain tokens
    std::chrono::steady_clock::time_point plain_since_{};
    bool plain_open_ = false;
    SpeculativeStats stats_;
};
