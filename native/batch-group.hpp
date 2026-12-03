#pragma once
// Step rendezvous of continuous batching (docs/continuous-batching.md). Every live slot runs on its own request thread
// and submits its next tokens here; one of the waiting threads becomes the leader, packs the pending submissions
// (batch-step.hpp) into one llama_batch, decodes it once and hands every slot the row of its last token. Sampling
// reads the context's logits, so it runs under the group lock, and the next decode waits until every slot of the
// previous step has sampled. Memory operations of a slot (sequence clear, reuse cut) run through exclusive(), which
// waits for the step boundary. A slot never waits for another request to end, only for the current step.
#include "batch-step.hpp"
#include <llama.h>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <vector>

/** The llama calls of a step; the host tests replace it with a fake (batch-group-tests.cpp). */
class BatchRunner {
public:
    virtual ~BatchRunner() = default;
    virtual int decode(const llama_batch &batch) = 0;                  // llama_decode
    virtual llama_token sample(llama_sampler *sampler, int32_t row) = 0; // llama_sampler_sample on that batch row
};

struct BatchTelemetry {
    uint64_t steps = 0, tokens = 0, outputs = 0;
    int max_outputs = 0, members = 0;
    double outputs_per_second = 0;
};

class BatchGroup {
public:
    BatchGroup(BatchRunner &runner, int n_batch, long gather_window_us = 3000)
        : runner_(runner), n_batch_(n_batch), window_us_(gather_window_us) {}

    /** A live slot: the gather rule waits for every member before a step (see gather_complete). */
    void join();
    void leave();

    /**
     * Decodes `count` tokens of `seq` at positions pos..pos+count-1 in the next step that has room. With a sampler, the
     * logits of the last token are sampled (and accepted by the sampler) before the following step can start.
     * Returns the sampled token, or LLAMA_TOKEN_NULL without a sampler. Throws when the step's decode failed.
     */
    llama_token submit(int seq, llama_pos pos, const llama_token *tokens, int count, llama_sampler *sampler, bool master);

    /** Runs `action` between steps: no decode is running and every slot of the last step has sampled. */
    template <class Action> auto exclusive(Action &&action) {
        std::unique_lock<std::mutex> lock(mutex_);
        changed_.wait(lock, [&] { return !decoding_ && readers_ == 0; });
        return action();
    }

    /** Prompt chunk for a slot now (prefill_chunk with the current member count). */
    int chunk() const;
    int n_batch() const { return n_batch_; }
    BatchTelemetry telemetry() const;

private:
    struct Pending {
        int seq; llama_pos pos; const llama_token *tokens; int count; llama_sampler *sampler; bool master;
        uint64_t order; std::chrono::steady_clock::time_point since;
        bool done = false, failed = false; int32_t row = -1;
    };
    bool step_ready(std::chrono::steady_clock::time_point now) const;
    void run_step(std::unique_lock<std::mutex> &lock);

    BatchRunner &runner_;
    const int n_batch_;
    const long window_us_;
    mutable std::mutex mutex_;
    std::condition_variable changed_;
    std::vector<Pending *> pending_;
    int members_ = 0, readers_ = 0;
    bool decoding_ = false;
    uint64_t order_ = 0;
    StepMeter meter_;
    // Batch arrays reused by every step (filled under the lock, read by llama_decode while the lock is released).
    std::vector<llama_token> token_;
    std::vector<llama_pos> pos_;
    std::vector<int32_t> n_seq_;
    std::vector<llama_seq_id> seq_;
    std::vector<llama_seq_id *> seq_ptr_;
    std::vector<int8_t> output_;
};
