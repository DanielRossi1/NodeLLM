#pragma once
#include <array>
#include <cstddef>
#include <cstdint>

// Detects a token span repeated back to back inside one paragraph, which the line guard cannot see because no
// newline separates the copies. A span is the last p tokens, with 12 <= p <= 170. It is a loop when the last
// r*p tokens are r copies of it: r = 3 for spans of 24 tokens or more, r = 4 for shorter spans, because short
// structures (table rows, list shapes) can legitimately repeat. The span must be primitive: a span made of a
// shorter block repeated (for example "}" lines) is not a loop of its own.
// Cost per token: one comparison per lag (at most 170) plus a few checks when a lag reaches its threshold.
// Storage is fixed (window of 512 tokens), so the hot path never allocates.
class TokenSpanGuard {
public:
    static constexpr size_t window = 512, min_span = 12, max_span = window / 3;

    // Feeds one generated token id; returns true when the tail of the stream is a repeated span.
    bool observe(int32_t token) {
        history_[head_] = token;
        head_ = (head_ + 1) % window;
        if (seen_ < window) ++seen_;
        for (size_t lag = 1; lag <= max_span; ++lag) {
            const bool matches = seen_ > lag && history_[(head_ + window - 1 - lag) % window] == token;
            run_[lag] = matches ? static_cast<uint16_t>(run_[lag] < window ? run_[lag] + 1 : window) : 0;
        }
        for (size_t period = min_span; period <= max_span; ++period) {
            const size_t need = (repeats(period) - 1) * period;
            if (run_[period] >= need && primitive(period, need)) return true;
        }
        return false;
    }

    void reset() { run_.fill(0); history_.fill(0); head_ = 0; seen_ = 0; }

private:
    static size_t repeats(size_t period) { return period < 24 ? 4 : 3; }

    // A span whose period divides into a shorter repeating block is not primitive: the shorter block is the loop.
    bool primitive(size_t period, size_t need) const {
        for (size_t divisor = 1; divisor < period; ++divisor)
            if (period % divisor == 0 && run_[divisor] >= need) return false;
        return true;
    }

    std::array<int32_t, window> history_{};
    std::array<uint16_t, max_span + 1> run_{};  // run_[lag]: consecutive tokens equal to the token `lag` earlier
    size_t head_ = 0, seen_ = 0;
};
