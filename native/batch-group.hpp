#pragma once
// Step rendezvous of continuous batching (docs/continuous-batching.md). Every live slot runs on its own request thread
// and submits its next tokens here; one of the waiting threads becomes the leader, plans the step (batch-step.hpp:
// decode lanes first, prompt pieces cut to the latency budget of batch-budget.hpp), decodes it once, copies the logits
// row of every sampling slot into that slot's private buffer and releases the lock. Slots sample from their own buffer
// in parallel, outside the lock, while the next step already gathers: nothing waits for another slot's sampling.
// Memory operations of a slot (sequence clear, reuse cut) run through exclusive(), which waits for the step boundary.
#include "batch-budget.hpp"
#include "batch-step.hpp"
#include <llama.h>
#include <chrono>
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <memory>
#include <mutex>
#include <vector>

/** The llama calls of a step; the host tests replace it with a fake (batch-group-tests.cpp). */
class BatchRunner {
public:
    virtual ~BatchRunner() = default;
    virtual int decode(const llama_batch &batch) = 0;                          // llama_decode
    virtual int vocab_size() = 0;                                              // floats of one logits row
    virtual void copy_logits(int32_t row, float *destination) = 0;             // row of the last decode; leader only
    virtual llama_token sample(llama_sampler *sampler, const float *logits, int vocab) = 0; // any thread, own sampler
};

struct BatchTelemetry {
    uint64_t steps = 0, tokens = 0, outputs = 0;
    int max_outputs = 0, members = 0;
    double outputs_per_second = 0;
    long window_us = 0;
};

class BatchGroup {
public:
    /** `fixed_window_us` > 0 pins the gather window (tests); 0 = dynamic (gather_window_us). */
    BatchGroup(BatchRunner &runner, int n_batch, long fixed_window_us = 0) : runner_(runner), n_batch_(n_batch), fixed_window_us_(fixed_window_us) {}

    /** A live slot (its sequence, when known): the gather rule waits for every member before a step. */
    void join(int seq = -1);
    void leave(int seq = -1);

    /**
     * Decodes `count` tokens of `seq` at positions pos..pos+count-1, possibly across several steps (the leader may take
     * only part of a prompt piece). With a sampler, the logits of the last token are copied into the slot's buffer and
     * sampled (and accepted by the sampler) on this thread. Returns the sampled token, or LLAMA_TOKEN_NULL without a
     * sampler. Throws when a step of this submission failed to decode.
     */
    llama_token submit(int seq, llama_pos pos, const llama_token *tokens, int count, llama_sampler *sampler, bool master);

    /**
     * Decodes `count` tokens of `seq` in one step (never split) and copies the logits of every row into `rows`
     * (count * vocab_size() floats): a verify batch of single-lane speculation. Throws when the step failed.
     */
    void submit_rows(int seq, llama_pos pos, const llama_token *tokens, int count, float *rows, bool master);
    int vocab_size() { return runner_.vocab_size(); }
    /** Draws from a row copied by submit_rows (the slot's own thread, the sampler is the slot's). */
    llama_token sample_row(llama_sampler *sampler, const float *logits) { return runner_.sample(sampler, logits, runner_.vocab_size()); }

    /** Runs `action` between steps: no decode is running (rows are copied before a step completes). */
    template <class Action> auto exclusive(Action &&action) {
        std::unique_lock<std::mutex> lock(mutex_);
        changed_.wait(lock, [&] { return !decoding_; });
        return action();
    }

    /** Prompt piece a slot offers now: the whole logical batch once the cost model can size the step, else a quarter. */
    int chunk() const;
    /** Live lanes in their decode phase (their last submission was one sampled token). */
    int decoding_members() const;
    /** Latency-budget cutting of prompt pieces (default off after the phone measurement in docs/continuous-batching.md); on = cut pieces of a quarter batch, the earlier policy. */
    void set_latency_budget(bool on) { budget_on_ = on; }
    int n_batch() const { return n_batch_; }
    BatchTelemetry telemetry() const;

private:
    struct Pending {
        int seq; llama_pos pos; const llama_token *tokens; int count; llama_sampler *sampler; bool master;
        uint64_t order; int consumed = 0;
        bool done = false, failed = false; int32_t row = -1; float *logits = nullptr;
        float *rows = nullptr; // submit_rows: destination of every row of the piece
    };
    long window_us(int64_t now_us) const;
    bool step_ready(std::chrono::steady_clock::time_point now) const;
    void run_step(std::unique_lock<std::mutex> &lock);
    void run_until_done(std::unique_lock<std::mutex> &lock, Pending &entry, bool decode_phase); // enqueue, lead steps, wait
    float *take_buffer();
    void give_buffer(float *buffer);

    BatchRunner &runner_;
    const int n_batch_;
    const long fixed_window_us_;
    std::atomic<bool> budget_on_{false};
    mutable std::mutex mutex_;
    std::condition_variable changed_;
    std::vector<Pending *> pending_;
    int members_ = 0;
    bool decoding_ = false;
    uint64_t order_ = 0;
    std::chrono::steady_clock::time_point gather_start_{};
    double step_us_ = 0;
    std::array<bool, TurnaroundTracker::kLanes> decode_phase_{};
    StepMeter meter_;
    StepCostModel cost_;
    TurnaroundTracker turnaround_;
    std::mutex pool_mutex_;
    std::vector<std::unique_ptr<float[]>> buffers_; // every row buffer ever made, owned here
    std::vector<float *> free_buffers_;
    // Batch arrays reused by every step (filled under the lock, read by llama_decode while the lock is released).
    std::vector<llama_token> token_;
    std::vector<llama_pos> pos_;
    std::vector<int32_t> n_seq_;
    std::vector<llama_seq_id> seq_;
    std::vector<llama_seq_id *> seq_ptr_;
    std::vector<int8_t> output_;
};
