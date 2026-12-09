#include "draft-selector.hpp"
#include <algorithm>

DraftSelector::DraftSelector(SuffixIndex *history, ContextDrafter *model_drafter, DraftSelectorConfig config)
    : index_(history), model_(model_drafter), config_(config), cost_(config.batch_cost) {
    if (!index_) { owned_ = std::make_unique<SuffixIndex>(); index_ = owned_.get(); }
    index_->reserve(config.reserve_tokens);  // before base_ is fixed: a later compaction would shift it
    base_ = index_->size();
}

DraftSelector::~DraftSelector() {
    index_->truncate(base_ + synced_);  // drops the provisional token, if any
    if (index_->size() > base_) index_->separator();  // the next conversation never matches across this one
}

void DraftSelector::sync(const std::vector<llama_token> &fed) {
    // The context only grows at proposal time (rejected batch tokens are already cut from `fed`); a shorter or
    // different tail (edited prompt) rebuilds the context part of the index.
    if (synced_ > fed.size() || index_->size() != base_ + synced_ + (provisional_ ? 1 : 0)) {
        index_->truncate(base_);
        base_ = index_->size();  // compaction may have dropped the oldest history: re-anchor on what is left
        synced_ = 0;
    } else if (provisional_ && synced_ < fed.size() && fed[synced_] == provisional_token_) {
        ++synced_;  // the provisional token was decoded: promote it instead of truncating and appending it again
    } else if (provisional_) {
        index_->truncate(base_ + synced_);
    }
    provisional_ = false;
    for (; synced_ < fed.size(); ++synced_) index_->append(fed[synced_]);
}

std::vector<llama_token> DraftSelector::propose(const std::vector<llama_token> &fed, llama_token first, int cap) {
    from_model_ = false;
    const int longest = std::min(config_.max_draft, cap);
    if (longest < 1) return {};
    sync(fed);
    index_->append(first);  // stays as the provisional token until the next sync
    provisional_ = true;
    provisional_token_ = first;
    SuffixDraft lookup = index_->draft(longest);
    const bool confident = !lookup.confidence.empty() && lookup.confidence[0] >= config_.lookup_confident;
    const bool probe = model_useful_ >= config_.mtp_probe_below || ++skipped_ % config_.mtp_probe_every == 0;
    if (confident || !model_ || !probe) {
        const int length = best_draft_length(lookup.confidence, cost_);
        lookup.tokens.resize(static_cast<size_t>(length));
        return lookup.tokens;
    }
    std::vector<float> confidence;
    std::vector<llama_token> tokens = model_->draft_gated(first, longest, config_.mtp_min_chain, confidence);
    if (confidence.size() != tokens.size()) return tokens;  // source without confidences: take its chain whole
    const int length = best_draft_length(confidence, cost_, model_->step_cost() > 0 ? model_->step_cost() : config_.mtp_step_cost);
    model_useful_ = 0.85f * model_useful_ + (length > 0 ? 0.15f : 0.0f);
    if (length == 0) {  // not worth a batch: the lookup draft may still be
        const int fallback = best_draft_length(lookup.confidence, cost_);
        lookup.tokens.resize(static_cast<size_t>(fallback));
        return lookup.tokens;
    }
    from_model_ = true;
    tokens.resize(static_cast<size_t>(length));
    return tokens;
}
