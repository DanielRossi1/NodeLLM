#pragma once
// Per-request runtime of the CPU engine: the persistent compute pool (compute-pool.hpp), the calling thread's core
// pin, reactive cancellation (abort-signal.hpp) and the thermal back-off (thermal-band.hpp). One object lives for the
// duration of generate(); everything it changes is undone in the destructor.
#include "engine.hpp"
#include "thermal-band.hpp"
#include <functional>

class RequestRuntime {
public:
    /** `cancelled` is the request's cancel predicate; it is only ever called on the constructing thread. */
    RequestRuntime(Engine &engine, llama_context *context, std::function<bool()> cancelled);
    ~RequestRuntime();
    RequestRuntime(const RequestRuntime &) = delete;
    RequestRuntime &operator=(const RequestRuntime &) = delete;

    /** After every generated token: applies the current thermal band (thread cap, pause between tokens). */
    void after_token();
    /** Warm-ups (prefix prefill ahead of a request) stop in the critical band. */
    bool warmup_allowed() const { return thermal_plan(current_thermal_band(), 1).allow_warmup; }

private:
    Engine &engine_;
    llama_context *context_;
    std::unique_ptr<ComputePool::CallerPin> pin_;
    int applied_decode_ = 0, applied_batch_ = 0;
};
