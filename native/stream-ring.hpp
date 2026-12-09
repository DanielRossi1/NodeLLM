#pragma once
// Ring of layer slots fed by one background reader thread. The compute thread brackets each block marker:
// block_begin(layer) before the layer's nodes run (waits until a streamed layer is in its slot), block_end(layer)
// after its marker node ran (releases the slot of the previous layer). Pure C++: no llama or ggml dependency.
#include <condition_variable>
#include <mutex>
#include <cstddef>
#include <cstdint>
#include <deque>
#include <functional>
#include <algorithm>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

struct StreamStats {
    uint64_t passes = 0;            // completed sweeps over all blocks (one per token or prefill batch)
    uint64_t reads = 0;             // completed slot loads
    uint64_t bytes_read = 0;        // total bytes loaded
    uint64_t read_ns = 0;           // reader time spent in the loader
    uint64_t wait_ns = 0;          // compute time blocked waiting for a slot
    uint64_t last_pass_bytes = 0;   // bytes loaded during the last completed sweep
    uint64_t last_pass_wait_ns = 0; // compute wait during the last completed sweep
};

class StreamRing {
public:
    /** Fills slot `slot` with the bytes of `layer`; returns the bytes read. Throws on failure (the decode then fails). */
    using Loader = std::function<uint64_t(int layer, size_t slot)>;

    /** `streamed[layer]` marks streamed blocks; a block b uses slot b % slot_count. slot_count must be at least 2. */
    StreamRing(size_t slot_count, std::vector<bool> streamed, Loader loader);
    ~StreamRing(); // stops and joins the reader thread
    StreamRing(const StreamRing &) = delete;
    StreamRing &operator=(const StreamRing &) = delete;

    /** Compute thread, before block `layer` runs. Throws std::runtime_error when a load failed, DecodeAborted when
     *  the abort check (set_abort_check) fires while it waits for storage; the wait wakes every kAbortPollMs. */
    void block_begin(int layer);
    /** Compute thread only, between requests: polled while block_begin waits for a slot. Empty = never aborts. */
    void set_abort_check(std::function<bool()> check) { abort_check_ = std::move(check); }
    static constexpr int kAbortPollMs = 20;
    /** Compute thread, after the marker node of block `layer` ran. */
    void block_end(int layer);
    /** Compute thread, at the result node after the last block (its marker's block_end runs at the block's START, so
     *  the last slot is still in use until here). The post layers read no streamed tensor: the slot is free, so the reader
     *  fills a full ring ahead across the token boundary. Ignored unless the current block is the last one. */
    void finish_sweep() {
        std::lock_guard<std::mutex> lock(mutex_);
        if (current_ < 0 || current_ % block_count() != block_count() - 1) return;
        finished_ = std::max(finished_, current_);
        enqueue_through(current_ + static_cast<int64_t>(slot_count_));
        changed_.notify_all();
    }
    StreamStats stats() const;

private:
    struct Slot { int64_t occupant = -1; bool ready = false; };
    struct Request { int64_t id; int layer; };
    int64_t block_count() const { return static_cast<int64_t>(streamed_.size()); }
    bool queued(int64_t id) const;
    void enqueue_through(int64_t limit);
    void discard_from(std::unique_lock<std::mutex> &lock, int64_t first);
    bool slot_free_for(const Request &request) const;
    void run();

    const size_t slot_count_;
    const std::vector<bool> streamed_;
    const Loader loader_;
    std::function<bool()> abort_check_;
    mutable std::mutex mutex_;
    std::condition_variable changed_;
    std::vector<Slot> slots_;
    std::deque<Request> queue_;
    int64_t next_enqueue_ = 0;   // next global block id to queue (id = pass * blocks + layer)
    int64_t current_ = -1;       // id of the block whose begin was seen last
    int64_t finished_ = -1;      // all ids up to this one are computed: their slots may be refilled
    int64_t pass_ = 0;
    bool started_ = false;
    bool busy_ = false;          // reader is inside the loader
    bool discarding_ = false;
    bool stop_ = false;
    std::string error_;          // first loader failure; the wait that needs the block throws it once
    bool error_reported_ = false; // set when block_begin threw error_; the next begin starts over from a clean ring
    uint64_t pass_bytes_base_ = 0, pass_wait_base_ = 0;
    StreamStats stats_;
    std::thread reader_;
};
