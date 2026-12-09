#pragma once
// Chooses the draft of one speculative step among the sources, by expected speed-up (draft-policy.hpp):
//  1. the suffix index (suffix-index.hpp: current context plus the user's earlier conversations) costs nothing;
//     a confident suffix draft is used as is;
//  2. otherwise the bound context drafter (MTP head) proposes, gated by its own confidence; each MTP step is a real
//     cost (about a third of a plain step on the host), so a chain stops when its probability product is low;
//  3. the draft is cut to the length that maximises expected tokens per unit of batch cost.
// Pure proposal logic: exactness is enforced by the speculative decoder's verification.
#include "context-drafter.hpp"
#include "draft-policy.hpp"
#include "suffix-index.hpp"
#include <memory>

struct DraftSelectorConfig {
    int max_draft = 3;
    std::vector<std::pair<int, float>> batch_cost = BatchCostModel::default_points();  // rows -> cost relative to one row
    float lookup_confident = 0.6f;  // first-token suffix confidence above which the model-based source is not asked
    float mtp_min_chain = 0.3f;     // MTP chain product below which the chain is not extended
    float mtp_step_cost = 0.3f;     // cost of one MTP step in plain-step units (measured per device, see REPORT)
    float mtp_probe_below = 0.25f;  // when fewer than this share of recent MTP calls gave a usable draft, ask only every probe_every-th step
    int mtp_probe_every = 6;
    size_t reserve_tokens = 0;      // context + answer tokens to come: the index keeps room so compaction cannot move base_
};

class DraftSelector {
public:
    // `history` = per-user corpus that outlives the request (nullptr: a private index holding only this context).
    DraftSelector(SuffixIndex *history, ContextDrafter *model_drafter, DraftSelectorConfig config);
    ~DraftSelector();
    // Draft for the context `fed` (committed tokens) followed by `first` (sampled, not yet decoded), at most `cap` long.
    std::vector<llama_token> propose(const std::vector<llama_token> &fed, llama_token first, int cap = INT32_MAX);
    void observe_verify(int rows, double ms, double plain_ms) { cost_.observe(rows, ms, plain_ms); }
    bool last_from_model() const { return from_model_; }

private:
    void sync(const std::vector<llama_token> &fed);

    SuffixIndex *index_;
    std::unique_ptr<SuffixIndex> owned_;
    ContextDrafter *model_;
    DraftSelectorConfig config_;
    BatchCostModel cost_;
    size_t base_ = 0, synced_ = 0;  // index position where this context starts; context tokens appended so far
    bool provisional_ = false;      // the index ends with `first` of the last proposal (not yet in the context)
    llama_token provisional_token_ = 0;
    bool from_model_ = false;
    float model_useful_ = 0.5f;  // smoothed share of model-source calls that produced a draft worth verifying
    int skipped_ = 0;
};
