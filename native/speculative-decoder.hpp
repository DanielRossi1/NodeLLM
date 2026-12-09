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
#include "speculative-accept.hpp"
#include "speculative-stats.hpp"
#include "explicit-positions.hpp"
#include <cstdint>
#include <deque>
#include <memory>
#include <vector>

class StreamedWeights;

struct SpeculativeToken {
    llama_token token;
    bool fed;  // already decoded into the context (the caller must not decode it again)
};

class SpeculativeDecoder {
public:
    // `fed` mirrors the tokens in the context (engine.cache.tokens); it is updated for every decode done here.
    SpeculativeDecoder(llama_context *context, StreamedWeights *weights, std::vector<llama_token> &fed, NgramDraftConfig config);

    // Next token as llama_sampler_sample(sampler, context, -1) would draw it; drafts only when `allow_draft`.
    // `remaining` = tokens the caller still wants including this one: drafts and the bonus token never exceed it.
    // A token drawn at a verify row (correction or bonus) is kept and becomes the head of the next verify batch.
    SpeculativeToken next(llama_sampler *sampler, const llama_vocab *vocab, bool allow_draft, int remaining = INT32_MAX);

    // Opt-in relaxed verification (spec-judge.hpp). Default Exact: output identical to plain decoding.
    void set_verify_policy(VerifyPolicy policy, float temperature) { accept_rule_ = AcceptRule{policy, temperature}; }

    // True while accepted or drawn tokens wait to be handed out (the caller must drain them before changing the context).
    bool has_buffered() const { return !ready_.empty() || has_pending_; }
    // Decodes one token that next() returned unfed, mirrors it in `fed`, and feeds the plain-step timing of the cost model.
    void decode_plain(llama_token token);
    void observe_plain_decode(double ms);  // a pure single-token metered decode took `ms`

    ~SpeculativeDecoder();  // logs "speculative drafted=… accepted=…" when anything was drafted

    // Plain decodes at explicit positions (image turns: M-RoPE advances by n_pos); null keeps the implicit positions of text.
    void set_positions(PositionCursor *positions) { positions_ = positions; }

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
    PositionCursor *positions_ = nullptr;
    std::unique_ptr<DraftSelector> selector_;
    ContextDrafter *drafter_;  // bound draft source (MTP), nullptr when none; preferred over n-gram lookup
    bool recurrent_;
    std::deque<llama_token> ready_;  // accepted and fed, not yet handed out
    bool has_pending_ = false;
    llama_token pending_ = 0;        // sampled, not fed (correction or bonus token)
    std::vector<uint8_t> snapshot_;
    int drafted_ = 0, accepted_ = 0;
    double plain_ms_ = 0;                                        // smoothed plain step (decode_plain)
    bool enabled_ = true;  // off for sliding-window caches
    AcceptRule accept_rule_;  // Exact unless set_verify_policy was called
    SpeculativeStats stats_;
};
