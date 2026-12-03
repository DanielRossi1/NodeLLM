#pragma once
// Draft source from a small separate model with the SAME vocabulary as the target (e.g. Qwen3.5-0.8B for Qwen3.5-2B).
// It runs in its own llama_context and only proposes tokens: the speculative decoder keeps a draft token only when the
// target's sampler draws it, so the output is exactly the target's plain decode (the draft model never decides).
//  - Lazy mirror: decoded() records the target's tokens by position; the draft context catches up inside propose().
//  - Rollback: propose() decodes the chain d1..d(k-1) into its context; when the target rejects part of it the context is
//    cut to the common prefix. Recurrent (hybrid) models cannot cut state, so a snapshot is kept before every chain
//    step and restored (then the attention KV is cut by position); no snapshot at the needed length: full re-prefill.
//  - Confidence of a token = softmax probability of the argmax; the chain stops when the product falls below min_chain.
#include "context-drafter.hpp"
#include <cstdint>
#include <map>
#include <memory>
#include <string>

class DraftModel final : public ContextDrafter {
public:
    // True when both models have the same vocabulary size and the same text for every token id.
    static bool same_vocabulary(const llama_model *a, const llama_model *b);
    // Loads `path` (CPU, `threads` threads) for `target` and binds itself to it. nullptr (reason in the native log)
    // when the file does not load or the vocabulary differs. `n_ctx` is the draft context length.
    static std::unique_ptr<DraftModel> create(llama_context *target, const std::string &path, int32_t n_ctx, int32_t threads);
    // Standalone form (tests, benches): no target context, tokens are passed to propose().
    static std::unique_ptr<DraftModel> open(const std::string &path, int32_t n_ctx, int32_t threads);
    ~DraftModel() override;

    void decoded(const llama_batch &batch) override;
    std::vector<llama_token> draft(llama_token last, int count) override;
    std::vector<llama_token> draft_gated(llama_token last, int count, float min_chain, std::vector<float> &confidence) override;
    // Chain after `sequence` (committed tokens followed by the sampled-not-yet-decoded one). Empty on failure.
    std::vector<llama_token> propose(const std::vector<llama_token> &sequence, int count, float min_chain, std::vector<float> &confidence);
    float step_cost() const override { return step_cost_; }
    void set_step_cost(float cost) { step_cost_ = cost; }  // measured per device (docs/speculative-decoding.md)
    const llama_model *model() const { return model_.get(); }
    double last_sync_ms() const { return sync_ms_; }   // timing of the latest propose(): catch-up batch / chain
    double last_chain_ms() const { return chain_ms_; }
    int last_sync_rows() const { return sync_rows_; }
    int resets() const { return resets_; }  // full re-prefills caused by a missing rollback snapshot

private:
    DraftModel() = default;
    bool decode(const llama_token *tokens, int32_t count);  // appends to tokens_; logits of the last row
    bool rollback(size_t keep);                              // false: caller must re-prefill
    void snapshot();
    void reset();

    llama_context *target_ = nullptr;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model_{nullptr, llama_model_free};
    std::unique_ptr<llama_context, decltype(&llama_free)> ctx_{nullptr, llama_free};
    std::vector<llama_token> committed_;  // target tokens by position (rewritten after rollback, see decoded())
    std::vector<llama_token> tokens_;     // inputs decoded in the draft context
    std::map<size_t, std::vector<uint8_t>> snapshots_;  // context length -> recurrent state
    bool recurrent_ = false;
    int32_t n_vocab_ = 0, n_batch_ = 0;
    double sync_ms_ = 0, chain_ms_ = 0;
    int sync_rows_ = 0, resets_ = 0;
    float step_cost_ = 0.4f;
};
