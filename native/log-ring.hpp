#pragma once
// Bounded, thread-safe store of the newest log lines; the oldest line is dropped first.
#include <cstddef>
#include <deque>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

class LogRing {
public:
    explicit LogRing(size_t capacity) : capacity_(capacity) {}

    void push(std::string line) {
        std::lock_guard<std::mutex> lock(guard_);
        lines_.push_back(std::move(line));
        if (lines_.size() > capacity_) lines_.pop_front();
    }

    std::vector<std::string> snapshot() const {
        std::lock_guard<std::mutex> lock(guard_);
        return {lines_.begin(), lines_.end()};
    }

    void clear() {
        std::lock_guard<std::mutex> lock(guard_);
        lines_.clear();
    }

private:
    size_t capacity_;
    mutable std::mutex guard_;
    std::deque<std::string> lines_;
};
