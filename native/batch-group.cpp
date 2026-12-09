#include "batch-group.hpp"
#include <algorithm>
#include <stdexcept>

using StepClock = std::chrono::steady_clock;

static int64_t micros(StepClock::time_point point) {
    return std::chrono::duration_cast<std::chrono::microseconds>(point.time_since_epoch()).count();
}

void BatchGroup::join(int) {
    std::lock_guard<std::mutex> lock(mutex_);
    ++members_;
}

void BatchGroup::leave(int seq) {
    std::lock_guard<std::mutex> lock(mutex_);
    --members_;
    if (seq >= 0 && seq < TurnaroundTracker::kLanes) decode_phase_[static_cast<size_t>(seq)] = false;
    changed_.notify_all(); // the waiting slots may now be every remaining member
}

int BatchGroup::decoding_members() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return static_cast<int>(std::count(decode_phase_.begin(), decode_phase_.end(), true));
}

int BatchGroup::chunk() const {
    std::lock_guard<std::mutex> lock(mutex_);
    const int decoders = static_cast<int>(std::count(decode_phase_.begin(), decode_phase_.end(), true));
    if (budget_on_ && cost_.prefill_budget(std::max(decoders, 1), false, n_batch_) >= 0) return n_batch_; // the leader cuts it to the budget
    return prefill_chunk(n_batch_, static_cast<size_t>(members_));
}

BatchTelemetry BatchGroup::telemetry() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return {meter_.steps(), meter_.total_tokens(), meter_.total_outputs(), meter_.max_outputs(), members_,
            meter_.outputs_per_second(), window_us(micros(StepClock::now()))};
}

long BatchGroup::window_us(int64_t now_us) const {
    return fixed_window_us_ > 0 ? fixed_window_us_ : gather_window_us(turnaround_.max_turnaround_us(now_us), step_us_);
}

bool BatchGroup::step_ready(StepClock::time_point now) const {
    if (pending_.empty()) return false;
    const long waited = static_cast<long>(std::chrono::duration_cast<std::chrono::microseconds>(now - gather_start_).count());
    return gather_complete(pending_.size(), static_cast<size_t>(std::max(members_, 0)), waited, window_us(micros(now)));
}

float *BatchGroup::take_buffer() {
    std::lock_guard<std::mutex> pool(pool_mutex_);
    if (free_buffers_.empty()) {
        buffers_.emplace_back(new float[static_cast<size_t>(runner_.vocab_size())]);
        return buffers_.back().get();
    }
    float *buffer = free_buffers_.back();
    free_buffers_.pop_back();
    return buffer;
}

void BatchGroup::give_buffer(float *buffer) {
    std::lock_guard<std::mutex> pool(pool_mutex_);
    free_buffers_.push_back(buffer);
}

void BatchGroup::run_until_done(std::unique_lock<std::mutex> &lock, Pending &entry, bool decode_phase) {
    const auto now = StepClock::now();
    turnaround_.submitted(entry.seq, micros(now));
    if (entry.seq >= 0 && entry.seq < TurnaroundTracker::kLanes) decode_phase_[static_cast<size_t>(entry.seq)] = decode_phase;
    // An idle group starts its gather timer with this submission; after a step it already runs from the step's end.
    if (pending_.empty() && !decoding_ && now - gather_start_ > std::chrono::microseconds(window_us(micros(now)))) gather_start_ = now;
    pending_.push_back(&entry);
    changed_.notify_all();
    while (!entry.done) {
        if (!decoding_ && step_ready(StepClock::now())) {
            run_step(lock);
            continue;
        }
        if (decoding_) {
            changed_.wait(lock);
            continue;
        }
        changed_.wait_until(lock, gather_start_ + std::chrono::microseconds(window_us(micros(StepClock::now()))));
    }
    if (entry.failed) throw std::runtime_error("Batch decode failed");
}

llama_token BatchGroup::submit(int seq, llama_pos pos, const llama_token *tokens, int count, llama_sampler *sampler, bool master) {
    if (count < 1 || count > n_batch_ || !tokens) throw std::runtime_error("Invalid batch submission");
    std::unique_lock<std::mutex> lock(mutex_);
    Pending entry{seq, pos, tokens, count, sampler, master, order_++};
    struct Return { // the row buffer goes back to the pool on every exit
        BatchGroup &group; float *&buffer;
        ~Return() { if (buffer) group.give_buffer(buffer); }
    } held{*this, entry.logits};
    if (sampler) entry.logits = take_buffer();
    run_until_done(lock, entry, count == 1 && sampler);
    lock.unlock();
    return sampler ? runner_.sample(sampler, entry.logits, runner_.vocab_size()) : LLAMA_TOKEN_NULL;
}

void BatchGroup::submit_rows(int seq, llama_pos pos, const llama_token *tokens, int count, float *rows, bool master) {
    if (count < 1 || count > n_batch_ || !tokens || !rows) throw std::runtime_error("Invalid batch submission");
    std::unique_lock<std::mutex> lock(mutex_);
    Pending entry{seq, pos, tokens, count, nullptr, master, order_++};
    entry.rows = rows;
    run_until_done(lock, entry, true);
}
