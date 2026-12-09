// One step of the group: plan, decode, copy the sampling rows (batch-group.hpp).
#include "batch-group.hpp"
#include <algorithm>

using StepClock = std::chrono::steady_clock;

// Called with the lock held by the leader; the lock is released only while llama_decode and the row copies run.
void BatchGroup::run_step(std::unique_lock<std::mutex> &lock) {
    std::vector<StepCandidate> candidates;
    candidates.reserve(pending_.size());
    int decoders = 0;
    bool master_decoding = false;
    for (const auto *entry : pending_) {
        const bool decode = entry->count == 1 && entry->sampler;
        candidates.push_back({entry->count - entry->consumed, entry->master, decode, entry->order, entry->rows != nullptr});
        decoders += decode ? 1 : 0;
        master_decoding = master_decoding || (decode && entry->master);
    }
    const auto takes = plan_step(candidates, n_batch_, budget_on_ ? cost_.prefill_budget(decoders, master_decoding, n_batch_) : -1);
    std::vector<Pending *> chosen, finishing;
    size_t total = 0;
    int outputs = 0, prefill_tokens = 0, step_decoders = 0;
    for (const auto &take : takes) {
        chosen.push_back(pending_[take.index]);
        total += static_cast<size_t>(take.count);
    }
    token_.resize(total); pos_.resize(total); n_seq_.assign(total, 1); seq_.resize(total); seq_ptr_.resize(total); output_.resize(total);
    size_t row = 0;
    for (size_t slot = 0; slot < takes.size(); ++slot) {
        Pending *entry = chosen[slot];
        const bool last = entry->consumed + takes[slot].count == entry->count;
        for (int k = 0; k < takes[slot].count; ++k, ++row) {
            token_[row] = entry->tokens[entry->consumed + k];
            pos_[row] = entry->pos + entry->consumed + k;
            seq_[row] = entry->seq;
            output_[row] = entry->rows || (entry->sampler && last && k == takes[slot].count - 1) ? 1 : 0;
        }
        entry->consumed += takes[slot].count;
        if (candidates[takes[slot].index].decode) ++step_decoders; else prefill_tokens += takes[slot].count;
        if (!last) continue;
        finishing.push_back(entry);
        if (entry->sampler) { entry->row = static_cast<int32_t>(row - 1); ++outputs; }
        if (entry->rows) { entry->row = static_cast<int32_t>(row) - entry->count; outputs += entry->count; }
    }
    pending_.erase(std::remove_if(pending_.begin(), pending_.end(), [&](Pending *entry) { return entry->consumed == entry->count; }), pending_.end());
    for (size_t i = 0; i < total; ++i) seq_ptr_[i] = &seq_[i];
    const llama_batch batch{static_cast<int32_t>(total), token_.data(), nullptr, pos_.data(), n_seq_.data(), seq_ptr_.data(), output_.data()};
    decoding_ = true;
    lock.unlock();
    const auto start = StepClock::now();
    int status;
    try { status = runner_.decode(batch); } catch (...) { status = -1; }
    const double ms = std::chrono::duration<double, std::milli>(StepClock::now() - start).count();
    try {
        if (status == 0)
            for (auto *entry : finishing) {
                if (entry->sampler) runner_.copy_logits(entry->row, entry->logits);
                for (int k = 0; entry->rows && k < entry->count; ++k)
                    runner_.copy_logits(entry->row + k, entry->rows + static_cast<size_t>(k) * static_cast<size_t>(runner_.vocab_size()));
            }
    } catch (...) { status = -1; }
    lock.lock();
    decoding_ = false;
    const auto end = StepClock::now();
    const int64_t end_us = std::chrono::duration_cast<std::chrono::microseconds>(end.time_since_epoch()).count();
    for (auto *entry : chosen) {
        if (status != 0 && entry->consumed < entry->count) { // a failed step ends a partly taken piece as well
            pending_.erase(std::remove(pending_.begin(), pending_.end(), entry), pending_.end());
            entry->done = true;
        }
        if (entry->consumed == entry->count || status != 0) { entry->done = true; entry->failed = status != 0; turnaround_.step_done(entry->seq, end_us); }
    }
    if (status == 0) {
        meter_.record(static_cast<int>(total), outputs, ms);
        cost_.record(step_decoders, prefill_tokens, ms);
        step_us_ = step_us_ > 0 ? 0.8 * step_us_ + 0.2 * ms * 1000.0 : ms * 1000.0;
    }
    gather_start_ = end;
    changed_.notify_all();
}
