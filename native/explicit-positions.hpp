#pragma once
// Next KV position of a sequence whose positions differ from its token count (M-RoPE images advance by n_pos, not n_tokens).
// Inactive by default: text-only requests keep the implicit positions of llama_batch_get_one.
#include <stdexcept>

class PositionCursor {
public:
    bool active() const { return next_ >= 0; }
    void start(int next) {
        if (next < 0) throw std::invalid_argument("Negative position");
        next_ = next;
    }
    int next() const { return next_; }
    /** Returns the position of one more token and advances. */
    int take() {
        if (!active()) throw std::logic_error("Position cursor not started");
        return next_++;
    }

private:
    int next_ = -1;
};
