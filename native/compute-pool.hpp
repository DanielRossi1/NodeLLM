#pragma once
// Persistent CPU compute pool for one llama context (ggml threadpool attached with llama_attach_threadpool).
// Without it ggml creates and joins its worker threads for every graph. The pool keeps them, pinned to the fastest
// cores found in sysfs (ggml's own discovery, reached through the backend registry), with the poll level chosen by the
// load mode: resident weights spin briefly between graphs, streamed weights never busy-wait on storage.
#include "llama.h"
#include "ggml-cpu.h"
#include <cstdint>
#include <memory>
#include <vector>

class ComputePool {
public:
    struct Plan {
        int decode_threads = 1;
        int batch_threads = 1;  // a second pool exists only when it differs from decode_threads
        bool streamed = false;
        bool operator==(const Plan &other) const {
            return decode_threads == other.decode_threads && batch_threads == other.batch_threads && streamed == other.streamed;
        }
    };
    /** Poll level of ggml_threadpool_params: 0 = sleep on a condition variable, 50 = ggml's default spin. */
    static constexpr uint32_t poll_level(bool streamed) { return streamed ? 0 : 50; }

    /** Null when the CPU backend does not expose the pool entry points (the caller keeps ggml's disposable pools). */
    static std::unique_ptr<ComputePool> create(const Plan &plan);
    ~ComputePool();
    ComputePool(const ComputePool &) = delete;
    ComputePool &operator=(const ComputePool &) = delete;

    const Plan &plan() const { return plan_; }
    void attach(llama_context *context);
    void detach(llama_context *context);
    /** Workers go to sleep (between requests). The next graph resumes them by itself; wake() does it ahead of time. */
    void park();
    void wake();
    /** Kernel thread ids of the pool workers (index 0 of each pool is the caller of llama_decode); 0 = not started. */
    std::vector<int32_t> tids() const;

    /** Pins the calling thread to the pool's cores for its lifetime and restores the previous mask (no-op without a mask). */
    class CallerPin {
    public:
        explicit CallerPin(const ComputePool &pool);
        ~CallerPin();
        CallerPin(const CallerPin &) = delete;
        CallerPin &operator=(const CallerPin &) = delete;
        bool active() const { return active_; }
    private:
        bool active_ = false;
        struct Saved;
        std::unique_ptr<Saved> saved_;
    };

private:
    ComputePool(const Plan &plan) : plan_(plan) {}
    Plan plan_;
    ggml_threadpool_t decode_ = nullptr, batch_ = nullptr;
    std::vector<bool> caller_mask_;  // CPUs the caller thread is pinned to (decode pool's mask); empty = unpinned
};
