#include "batch-group.hpp"
#include <algorithm>
#include <stdexcept>

using StepClock = std::chrono::steady_clock;

void BatchGroup::join() {
    std::lock_guard<std::mutex> lock(mutex_);
    ++members_;
}

void BatchGroup::leave() {
    std::lock_guard<std::mutex> lock(mutex_);
    --members_;
    changed_.notify_all(); // the waiting slots may now be every remaining member
}

int BatchGroup::chunk() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return prefill_chunk(n_batch_, static_cast<size_t>(members_));
}

BatchTelemetry BatchGroup::telemetry() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return {meter_.steps(), meter_.total_tokens(), meter_.total_outputs(), meter_.max_outputs(), members_,
            meter_.outputs_per_second()};
}

bool BatchGroup::step_ready(StepClock::time_point now) const {
    if (pending_.empty()) return false;
    auto oldest = pending_.front()->since;
    for (const auto *entry : pending_) oldest = std::min(oldest, entry->since);
    const long waited = static_cast<long>(std::chrono::duration_cast<std::chrono::microseconds>(now - oldest).count());
    return gather_complete(pending_.size(), static_cast<size_t>(std::max(members_, 0)), waited, window_us_);
}

llama_token BatchGroup::submit(int seq, llama_pos pos, const llama_token *tokens, int count, llama_sampler *sampler, bool master) {
    if (count < 1 || count > n_batch_ || !tokens) throw std::runtime_error("Invalid batch submission");
    std::unique_lock<std::mutex> lock(mutex_);
    Pending entry{seq, pos, tokens, count, sampler, master, order_++, StepClock::now()};
    pending_.push_back(&entry);
    changed_.notify_all();
    while (!entry.done) {
        if (!decoding_ && readers_ == 0 && step_ready(StepClock::now())) {
            run_step(lock);
            continue;
        }
        if (decoding_ || readers_ > 0) {
            changed_.wait(lock);
            continue;
        }
        auto oldest = entry.since;
        for (const auto *other : pending_) oldest = std::min(oldest, other->since);
        changed_.wait_until(lock, oldest + std::chrono::microseconds(window_us_));
    }
    if (entry.failed) throw std::runtime_error("Batch decode failed");
    if (!sampler) return LLAMA_TOKEN_NULL;
    struct Release { // the next step may start once this slot has read its logits, whatever sample() does
        BatchGroup &group;
        ~Release() { --group.readers_; group.changed_.notify_all(); }
    } release{*this};
    return runner_.sample(sampler, entry.row);
}

// Called with the lock held by the leader; the lock is released only while llama_decode runs.
void BatchGroup::run_step(std::unique_lock<std::mutex> &lock) {
    std::vector<StepCandidate> candidates;
    candidates.reserve(pending_.size());
    for (const auto *entry : pending_) candidates.push_back({entry->count, entry->master, entry->order});
    std::vector<Pending *> chosen;
    for (const size_t index : pack_step(candidates, n_batch_)) chosen.push_back(pending_[index]);
    std::vector<Pending *> rest;
    for (auto *entry : pending_)
        if (std::find(chosen.begin(), chosen.end(), entry) == chosen.end()) rest.push_back(entry);
    pending_.swap(rest);
    size_t total = 0;
    for (const auto *entry : chosen) total += static_cast<size_t>(entry->count);
    token_.resize(total); pos_.resize(total); n_seq_.assign(total, 1); seq_.resize(total); seq_ptr_.resize(total); output_.resize(total);
    size_t row = 0;
    int outputs = 0;
    for (auto *entry : chosen) {
        for (int k = 0; k < entry->count; ++k, ++row) {
            token_[row] = entry->tokens[k];
            pos_[row] = entry->pos + k;
            seq_[row] = entry->seq;
            output_[row] = entry->sampler && k == entry->count - 1 ? 1 : 0;
        }
        if (entry->sampler) { entry->row = static_cast<int32_t>(row - 1); ++outputs; }
    }
    for (size_t i = 0; i < total; ++i) seq_ptr_[i] = &seq_[i];
    const llama_batch batch{static_cast<int32_t>(total), token_.data(), nullptr, pos_.data(), n_seq_.data(), seq_ptr_.data(), output_.data()};
    decoding_ = true;
    lock.unlock();
    const auto start = StepClock::now();
    int status;
    try { status = runner_.decode(batch); } catch (...) { status = -1; }
    const double ms = std::chrono::duration<double, std::milli>(StepClock::now() - start).count();
    lock.lock();
    decoding_ = false;
    for (auto *entry : chosen) {
        entry->done = true;
        entry->failed = status != 0;
        if (!entry->failed && entry->sampler) ++readers_;
    }
    if (status == 0) meter_.record(static_cast<int>(total), outputs, ms);
    changed_.notify_all();
}
