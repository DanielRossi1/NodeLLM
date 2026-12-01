#pragma once
#include <deque>
#include <string>

// Detects degenerate output: the same block of 1..8 non-empty lines repeated consecutively.
// Measured on MiniCPM5 (16 October): one sentence repeated 261 times in reasoning, four comment lines
// ~70 times each in an answer. A block must carry at least 40 characters so short code lines such as
// "}" or "]," never count; one line needs 8 repetitions, longer blocks 5.
class LoopGuard {
public:
    bool observe(const char *data, size_t size) {
        bool looping = false;
        for (size_t index = 0; index < size; ++index) {
            if (data[index] != '\n') { if (line_.size() < 512) line_.push_back(data[index]); continue; }
            const auto start = line_.find_first_not_of(" \t\r"), end = line_.find_last_not_of(" \t\r");
            if (start != std::string::npos) { lines_.push_back(line_.substr(start, end - start + 1)); if (lines_.size() > 128) lines_.pop_front(); }
            line_.clear();
            looping = looping || repeating();
        }
        return looping;
    }
    void reset() { lines_.clear(); line_.clear(); }
private:
    bool repeating() const {
        for (size_t period = 1; period <= 8; ++period) {
            const size_t repeats = period == 1 ? 8 : 5, span = period * repeats;
            if (lines_.size() < span) continue;
            size_t characters = 0;
            for (size_t offset = 0; offset < period; ++offset) characters += lines_[lines_.size() - 1 - offset].size();
            if (characters < 40) continue;
            bool same = true;
            for (size_t offset = 0; same && offset + period < span; ++offset)
                same = lines_[lines_.size() - 1 - offset] == lines_[lines_.size() - 1 - offset - period];
            if (same) return true;
        }
        return false;
    }
    std::deque<std::string> lines_;
    std::string line_;
};
