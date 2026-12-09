#pragma once
// Fail-closed order check for block streaming, fed by the scheduler callback before each node runs. A decode is
// trusted only when its block markers arrive as 0..block_count-1 in order and no node reads a ring slot before the
// marker that makes the slot valid. Pure C++: no llama or ggml dependency.
#include <cstdint>
#include <stdexcept>
#include <string>

class StreamMarkerWalk {
public:
    explicit StreamMarkerWalk(int block_count) : blocks_(block_count) {
        if (block_count < 1) throw std::invalid_argument("marker walk needs at least one block");
    }

    /** Start of one decode: every sweep begins at marker 0. */
    void reset() { next_ = 0; current_ = -1; sweeps_ = 0; }

    /** The marker node of `layer` is about to run. Throws unless it is the next expected marker. */
    void marker(int layer) {
        if (layer != next_)
            throw std::runtime_error("Streaming marker " + std::to_string(layer) + " arrived out of order (expected " +
                                     std::to_string(next_) + "); the graph does not match the streaming plan.");
        current_ = layer;
        next_ = (layer + 1) % blocks_;
        if (next_ == 0) ++sweeps_;
    }

    /** A node reads a tensor that lives in a ring slot and belongs to `layer` (-1: not a block tensor). Throws unless
     * that layer's marker was the last one seen: earlier means the slot is not filled yet, later means it was recycled. */
    void ring_read(int layer) const {
        if (layer < 0 || layer != current_)
            throw std::runtime_error("Streaming ring tensor of block " + std::to_string(layer) + " read while block " +
                                     std::to_string(current_) + " is current; the graph does not match the streaming plan.");
    }

    /** Completed sweeps since reset() and whether the last one reached the final marker (no sweep left half done). */
    int sweeps() const { return sweeps_; }
    bool complete() const { return sweeps_ > 0 && next_ == 0; }

private:
    int blocks_;
    int next_ = 0;
    int current_ = -1;
    int sweeps_ = 0;
};
