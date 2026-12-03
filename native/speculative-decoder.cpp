#include "speculative-decoder.hpp"
#include "decode-meter.hpp"
#include "llama-log.hpp"
#include <algorithm>
#include <chrono>
#include <cstdlib>
#include <string>
#include <stdexcept>

SpeculativeDecoder::SpeculativeDecoder(llama_context *context, StreamedWeights *weights, std::vector<llama_token> &fed,
                                       NgramDraftConfig config)
    : context_(context), weights_(weights), fed_(fed), config_(config), drafter_(drafter_for(context)) {
    const llama_model *model = llama_get_model(context);
    recurrent_ = llama_model_is_recurrent(model) || llama_model_is_hybrid(model);
}

SpeculativeDecoder::~SpeculativeDecoder() {
    if (drafted_ > 0) record_native_log("speculative drafted=" + std::to_string(drafted_) + " accepted=" +
                                     std::to_string(accepted_) + (drafter_ ? " source=mtp+suffix" : " source=suffix"));
}

namespace {
double since(std::chrono::steady_clock::time_point start) {
    return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count();
}
}  // namespace

SpeculativeToken SpeculativeDecoder::next(llama_sampler *sampler, const llama_vocab *vocab, bool allow_draft) {
    if (!ready_.empty()) {
        const llama_token token = ready_.front();
        ready_.pop_front();
        return {token, true};
    }
    if (has_pending_) {
        has_pending_ = false;
        return {pending_, false};
    }
    const llama_token first = llama_sampler_sample(sampler, context_, -1);
    if (!allow_draft || llama_vocab_is_eog(vocab, first)) return {first, false};
    const auto drafting = std::chrono::steady_clock::now();
    if (plain_open_) {  // the gap since the last plain token was returned is the caller's single-token decode
        const double gap = std::chrono::duration<double, std::milli>(drafting - plain_since_).count();
        plain_ms_ = plain_ms_ > 0 ? 0.9 * plain_ms_ + 0.1 * gap : gap;
        plain_open_ = false;
    }
    if (!selector_) {
        DraftSelectorConfig selection;
        selection.max_draft = config_.max_draft;
        selection.batch_cost = BatchCostModel::parse(getenv("NODELLM_BATCH_COST"));  // device curve override, see draft-policy.hpp
        selector_ = std::make_unique<DraftSelector>(history_, drafter_, selection);
    }
    auto draft = selector_->propose(fed_, first);
    stats_.draft_ms += since(drafting);
    if (draft.empty()) ++stats_.empty_drafts;
    const auto verifying = std::chrono::steady_clock::now();
    if (draft.empty() || !verify_batch(first, draft)) {
        plain_since_ = std::chrono::steady_clock::now();
        plain_open_ = true;
        return {first, false};
    }
    const double verify_ms = since(verifying);
    stats_.verify_ms += verify_ms;
    if (plain_ms_ > 0) selector_->observe_verify(static_cast<int>(draft.size()) + 1, verify_ms, plain_ms_);
    ++stats_.batches;
    // The batch row i holds the distribution after token i: keep draft[i] only if the sampler draws exactly it.
    const size_t base = fed_.size() - draft.size() - 1;
    size_t kept = 0;
    for (; kept < draft.size(); ++kept) {
        const llama_token drawn = llama_sampler_sample(sampler, context_, static_cast<int32_t>(kept));
        if (drawn != draft[kept] || llama_vocab_is_eog(vocab, drawn)) {
            pending_ = drawn;
            break;
        }
    }
    if (kept == draft.size()) pending_ = llama_sampler_sample(sampler, context_, static_cast<int32_t>(kept));
    has_pending_ = true;
    drafted_ += static_cast<int>(draft.size());
    accepted_ += static_cast<int>(kept);
    ++stats_.accepted_histogram[std::min<size_t>(kept, 32)];
    const auto rolling = std::chrono::steady_clock::now();
    if (kept < draft.size()) rollback(base, base + 1 + kept);
    stats_.rollback_ms += since(rolling);
    ready_.assign(draft.begin(), draft.begin() + static_cast<long>(kept));
    return {first, true};
}

// Decodes [first, draft...] with logits for every row; false (nothing decoded) when a snapshot cannot be taken.
bool SpeculativeDecoder::verify_batch(llama_token first, const std::vector<llama_token> &draft) {
    if (recurrent_ && !native_rollback(draft.size())) {
        const size_t size = llama_state_seq_get_size_ext(context_, 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY);
        snapshot_.resize(size);
        if (size == 0 || llama_state_seq_get_data_ext(context_, snapshot_.data(), size, 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY) != size)
            return false;
    }
    const llama_pos start = llama_memory_seq_pos_max(llama_get_memory(context_), 0) + 1;
    const int count = static_cast<int>(draft.size()) + 1;
    llama_batch batch = llama_batch_init(count, 0, 1);
    for (int i = 0; i < count; ++i) {
        batch.token[i] = i == 0 ? first : draft[static_cast<size_t>(i - 1)];
        batch.pos[i] = start + i;
        batch.n_seq_id[i] = 1;
        batch.seq_id[i][0] = 0;
        batch.logits[i] = 1;
    }
    batch.n_tokens = count;
    const int result = decode_metered(context_, weights_, batch);
    llama_batch_free(batch);
    if (result != 0) throw std::runtime_error("Speculative batch decode failed");
    fed_.push_back(first);
    fed_.insert(fed_.end(), draft.begin(), draft.end());
    return true;
}

bool SpeculativeDecoder::native_rollback(size_t drafted) const {
    return llama_n_rs_seq(context_) >= static_cast<uint32_t>(drafted);
}

// Keeps the first `keep` fed tokens. Attention KV is cut by position; a recurrent state cannot be cut, so it is
// restored to the snapshot taken before the batch and the kept batch tokens are decoded again.
void SpeculativeDecoder::rollback(size_t batch_start, size_t keep) {
    llama_memory_t memory = llama_get_memory(context_);
    // Transformers cut the KV by position; recurrent models with per-token state snapshots (n_rs_seq) roll back natively.
    if (!recurrent_ || native_rollback(fed_.size() - batch_start - 1)) {
        if (!llama_memory_seq_rm(memory, 0, static_cast<llama_pos>(keep), -1)) throw std::runtime_error("Draft rollback failed");
        fed_.resize(keep);
        return;
    }
    std::vector<llama_token> replay(fed_.begin() + static_cast<long>(batch_start), fed_.begin() + static_cast<long>(keep));
    if (llama_state_seq_set_data_ext(context_, snapshot_.data(), snapshot_.size(), 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY) == 0 ||
        !llama_memory_seq_rm(memory, 0, static_cast<llama_pos>(batch_start), -1))
        throw std::runtime_error("Recurrent draft rollback failed");
    fed_.resize(batch_start);
    if (decode_metered(context_, weights_, llama_batch_get_one(replay.data(), static_cast<int32_t>(replay.size()))) != 0)
        throw std::runtime_error("Draft replay decode failed");
    fed_.insert(fed_.end(), replay.begin(), replay.end());
}
