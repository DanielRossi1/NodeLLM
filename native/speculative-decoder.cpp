#include "speculative-decoder.hpp"
#include "decode-meter.hpp"
#include "positioned-decode.hpp"
#include "llama-log.hpp"
#include "sampling-direct.hpp"
#include "speculative-accept.hpp"
#include "speculative-draft.hpp"
#include "speculative-limits.hpp"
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
    enabled_ = llama_model_n_swa(model) == 0;  // a sliding-window cache cannot be cut back to an arbitrary position
}

namespace {
double since(std::chrono::steady_clock::time_point start) {
    return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count();
}
}  // namespace

SpeculativeDecoder::~SpeculativeDecoder() {
    if (stats_.batches > 0 || stats_.empty_drafts > 0)
        record_native_log("speculative drafted=" + std::to_string(drafted_) + " accepted=" + std::to_string(accepted_) +
                          (drafter_ ? " source=mtp+suffix " : " source=suffix ") + stats_.summary());
}

void SpeculativeDecoder::observe_plain_decode(double ms) { plain_ms_ = plain_ms_ > 0 ? 0.9 * plain_ms_ + 0.1 * ms : ms; }

void SpeculativeDecoder::decode_plain(llama_token token) {
    const auto start = std::chrono::steady_clock::now();
    if (decode_tokens(context_, weights_, &token, 1, positions_) != 0) throw std::runtime_error("Token decode failed");
    observe_plain_decode(since(start));  // only this pure one-token decode feeds the plain-step estimate
    fed_.push_back(token);
}

SpeculativeToken SpeculativeDecoder::next(llama_sampler *sampler, const llama_vocab *vocab, bool allow_draft, int remaining) {
    if (!ready_.empty()) {  // accepted and fed: always handed out before anything new is decided
        const llama_token token = ready_.front();
        ready_.pop_front();
        return {token, true};
    }
    llama_token first = pending_;
    if (has_pending_) has_pending_ = false;  // already drawn and accepted by the sampler: never resampled
    else first = sample_token(sampler, context_, -1);
    if (!enabled_ || !allow_draft || remaining < 2 || llama_vocab_is_eog(vocab, first)) return {first, false};
    const llama_pos position = llama_memory_seq_pos_max(llama_get_memory(context_), 0) + 1;
    const int free = context_free(llama_n_ctx(context_), llama_n_ctx_seq(context_), position);
    if (position != static_cast<llama_pos>(fed_.size()) || free < 2) return {first, false};
    const int cap = draft_cap(config_.max_draft, remaining, free, static_cast<int>(llama_n_batch(context_)),
                              static_cast<int>(llama_n_ubatch(context_)));
    if (cap < 1) return {first, false};
    const auto drafting = std::chrono::steady_clock::now();
    if (!selector_) {
        DraftSelectorConfig selection;
        selection.max_draft = config_.max_draft;
        selection.reserve_tokens = fed_.size() + static_cast<size_t>(std::min(remaining, 1 << 20)) + 2;
        selection.batch_cost = BatchCostModel::parse(getenv("NODELLM_BATCH_COST"));  // device curve override, see draft-policy.hpp
        selector_ = std::make_unique<DraftSelector>(history_, drafter_, selection);
    }
    auto draft = speculative_draft(sampler, vocab, *selector_, fed_, first, cap);
    stats_.draft_ms += since(drafting);
    if (draft.empty()) ++stats_.empty_drafts;
    const auto verifying = std::chrono::steady_clock::now();
    if (draft.empty() || !verify_batch(first, draft)) return {first, false};
    const double verify_ms = since(verifying);
    stats_.verify_ms += verify_ms;
    if (plain_ms_ > 0) selector_->observe_verify(static_cast<int>(draft.size()) + 1, verify_ms, plain_ms_);
    ++stats_.batches;
    // The batch row i holds the distribution after token i: keep draft[i] only if the sampler draws exactly it.
    const size_t base = fed_.size() - draft.size() - 1;
    const AcceptOutcome outcome = accept_draft(sampler, context_, vocab, draft, accept_rule_);
    const size_t kept = outcome.kept;
    stats_.relaxed_accepts += static_cast<int>(outcome.relaxed);
    if (outcome.pending) { pending_ = outcome.token; has_pending_ = true; }
    if (kept == draft.size() && bonus_wanted(remaining, draft.size())) {
        pending_ = sample_token(sampler, context_, static_cast<int32_t>(kept));
        has_pending_ = true;
    }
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
