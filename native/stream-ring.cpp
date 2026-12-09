#include "stream-ring.hpp"
#include "abort-signal.hpp"
#include <algorithm>
#include <chrono>
#include <stdexcept>

namespace {
uint64_t elapsed_ns(std::chrono::steady_clock::time_point since) {
    return static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(
        std::chrono::steady_clock::now() - since).count());
}
} // namespace

StreamRing::StreamRing(size_t slot_count, std::vector<bool> streamed, Loader loader)
    : slot_count_(slot_count), streamed_(std::move(streamed)), loader_(std::move(loader)), slots_(slot_count) {
    if (slot_count_ < 2) throw std::invalid_argument("streaming ring needs at least two slots");
    if (streamed_.empty()) throw std::invalid_argument("streaming ring needs at least one block");
    reader_ = std::thread(&StreamRing::run, this);
}

StreamRing::~StreamRing() {
    {
        std::lock_guard<std::mutex> lock(mutex_);
        stop_ = true;
    }
    changed_.notify_all();
    if (reader_.joinable()) reader_.join();
}

bool StreamRing::queued(int64_t id) const {
    return std::any_of(queue_.begin(), queue_.end(), [id](const Request &request) { return request.id == id; });
}

void StreamRing::enqueue_through(int64_t limit) {
    for (; next_enqueue_ <= limit; ++next_enqueue_) {
        const int layer = static_cast<int>(next_enqueue_ % block_count());
        if (streamed_[static_cast<size_t>(layer)]) queue_.push_back(Request{next_enqueue_, layer});
    }
}

/** Drops every request and every slot filled for ids >= first (stale after an aborted sweep); waits for the reader. */
void StreamRing::discard_from(std::unique_lock<std::mutex> &lock, int64_t first) {
    discarding_ = true;
    changed_.wait(lock, [this] { return !busy_; });
    queue_.clear();
    for (auto &slot : slots_) {
        if (slot.occupant >= first) slot = Slot{};
    }
    next_enqueue_ = first;
    discarding_ = false;
    changed_.notify_all();
}

bool StreamRing::slot_free_for(const Request &request) const {
    const int64_t occupant = slots_[static_cast<size_t>(request.layer) % slot_count_].occupant;
    return occupant < 0 || occupant <= finished_;
}

void StreamRing::block_begin(int layer) {
    if (layer < 0 || layer >= block_count()) throw std::out_of_range("streaming block index is outside the model");
    std::unique_lock<std::mutex> lock(mutex_);
    if (layer == 0) {
        if (started_) ++pass_;
        pass_bytes_base_ = stats_.bytes_read;
        pass_wait_base_ = stats_.wait_ns;
    }
    started_ = true;
    const int64_t id = pass_ * block_count() + layer;
    current_ = id;
    // Layer 0 starts a sweep after the previous one ended; any other block begins while id-1 still computes its tail.
    finished_ = std::max(finished_, layer == 0 ? id - 1 : id - 2);
    if (!streamed_[static_cast<size_t>(layer)]) {
        enqueue_through(id + static_cast<int64_t>(slot_count_) - 1);
        changed_.notify_all();
        return;
    }
    // A failure already reported ends its sweep: this begin drops the stale requests and retries the read.
    if (error_reported_) { discard_from(lock, id); error_.clear(); error_reported_ = false; }
    const size_t slot = static_cast<size_t>(layer) % slot_count_;
    if (slots_[slot].occupant != id && !queued(id)) discard_from(lock, id); // not requested: stale ids in the way
    enqueue_through(id + static_cast<int64_t>(slot_count_) - 1);
    changed_.notify_all();
    const auto waiting_since = std::chrono::steady_clock::now();
    const auto ready = [&] { return !error_.empty() || (slots_[slot].occupant == id && slots_[slot].ready); };
    while (!changed_.wait_for(lock, std::chrono::milliseconds(kAbortPollMs), ready)) {
        if (!abort_check_ || !abort_check_()) continue;
        stats_.wait_ns += elapsed_ns(waiting_since);
        error_reported_ = true;  // like a failed read: the next begin drops the stale requests and starts clean
        throw DecodeAborted();
    }
    stats_.wait_ns += elapsed_ns(waiting_since);
    if (!error_.empty()) { error_reported_ = true; throw std::runtime_error(error_); }
}

void StreamRing::block_end(int layer) {
    if (layer < 0 || layer >= block_count()) throw std::out_of_range("streaming block index is outside the model");
    std::lock_guard<std::mutex> lock(mutex_);
    const int64_t id = pass_ * block_count() + layer;
    if (id != current_) return; // no matching begin: nothing to release
    finished_ = std::max(finished_, id - 1);
    if (layer == block_count() - 1) {
        stats_.passes++;
        stats_.last_pass_bytes = stats_.bytes_read - pass_bytes_base_;
        stats_.last_pass_wait_ns = stats_.wait_ns - pass_wait_base_;
    }
    enqueue_through(id + static_cast<int64_t>(slot_count_) - 1);
    changed_.notify_all();
}

StreamStats StreamRing::stats() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return stats_;
}

void StreamRing::run() {
    std::unique_lock<std::mutex> lock(mutex_);
    while (true) {
        changed_.wait(lock, [this] {
            return stop_ || (error_.empty() && !discarding_ && !queue_.empty() && slot_free_for(queue_.front()));
        });
        if (stop_) return;
        const Request request = queue_.front();
        queue_.pop_front();
        const size_t slot = static_cast<size_t>(request.layer) % slot_count_;
        slots_[slot] = Slot{request.id, false};
        busy_ = true;
        lock.unlock();
        std::string failure;
        uint64_t bytes = 0;
        const auto started = std::chrono::steady_clock::now();
        try {
            bytes = loader_(request.layer, slot);
        } catch (const std::exception &error) {
            failure = error.what();
        }
        const uint64_t spent = elapsed_ns(started);
        lock.lock();
        busy_ = false;
        stats_.read_ns += spent;
        if (failure.empty()) {
            slots_[slot].ready = true;
            stats_.reads++;
            stats_.bytes_read += bytes;
        } else if (error_.empty()) {
            error_ = "Streaming read failed: " + failure;
        }
        changed_.notify_all();
    }
}
