#pragma once
// Reactive cancellation of a running graph. llama.cpp polls the abort callback between graph nodes on every worker
// thread, so a cancel stops a decode after at most one node instead of after the whole token or prompt chunk.
//  - request(): any thread, takes effect at the next node (JNI nativeRequestAbort, an HTTP disconnect, ...).
//  - poll: the request's own cancel predicate (the Java callback's isCancelled). It needs the JNI environment of the
//    request thread, so only that thread evaluates it, at most once per kPollIntervalMs.
// Pure C++ (no llama types) so the timing contract is host-tested (abort-signal-tests.cpp).
#include <atomic>
#include <chrono>
#include <functional>
#include <stdexcept>
#include <thread>

/** llama_decode was stopped by the abort callback (llama returns 2). The context memory was rolled back to the last batch. */
struct DecodeAborted : std::runtime_error {
    DecodeAborted() : std::runtime_error("Generation cancelled") {}
};
inline constexpr int kDecodeAbortedStatus = 2; // llama_decode: GGML_STATUS_ABORTED

class AbortSignal {
public:
    static constexpr int kPollIntervalMs = 25;
    static constexpr unsigned kNodesPerClockRead = 32; // the owner thread reads the clock once per this many callbacks

    /** Starts a request owned by the calling thread. `poll` runs only on this thread. */
    void arm(std::function<bool()> poll) {
        poll_ = std::move(poll);
        owner_ = std::this_thread::get_id();
        last_poll_ = Clock::now();
        calls_ = 0;
        requested_.store(false, std::memory_order_relaxed);
        fired_.store(false, std::memory_order_relaxed);
        graph_stopped.store(false, std::memory_order_relaxed);
        armed_.store(true, std::memory_order_release);
    }
    void disarm() { armed_.store(false, std::memory_order_release); poll_ = nullptr; }
    void request() { requested_.store(true, std::memory_order_relaxed); }
    bool requested() const { return requested_.load(std::memory_order_relaxed); }
    /** The callback reported an abort to ggml during this request. */
    bool fired() const { return fired_.load(std::memory_order_relaxed); }

    /** Owner thread only, no interval: for waits that already wake every few milliseconds (StreamRing::block_begin). */
    bool poll_now() {
        if (!armed_.load(std::memory_order_acquire)) return false;
        if (!requested_.load(std::memory_order_relaxed) && poll_ && poll_()) requested_.store(true, std::memory_order_relaxed);
        if (requested_.load(std::memory_order_relaxed)) fired_.store(true, std::memory_order_relaxed);
        return requested_.load(std::memory_order_relaxed);
    }

    /** Set when an abort callback stopped a graph; llama then logs its own ERROR lines for that graph (log-filter.hpp treats
     *  them as the cancel they are). Cleared when the next request is armed. */
    static inline std::atomic<bool> graph_stopped{false};

    /** ggml_abort_callback: user_data is the AbortSignal. true = stop the graph. */
    static bool callback(void *self) { return static_cast<AbortSignal *>(self)->check(); }

private:
    using Clock = std::chrono::steady_clock;
    bool check() {
        if (!armed_.load(std::memory_order_acquire)) return false;
        if (!requested_.load(std::memory_order_relaxed) && std::this_thread::get_id() == owner_ && poll_ &&
            ++calls_ % kNodesPerClockRead == 0) {
            const auto now = Clock::now();
            if (now - last_poll_ >= std::chrono::milliseconds(kPollIntervalMs)) {
                last_poll_ = now;
                if (poll_()) requested_.store(true, std::memory_order_relaxed);
            }
        }
        if (!requested_.load(std::memory_order_relaxed)) return false;
        fired_.store(true, std::memory_order_relaxed);
        graph_stopped.store(true, std::memory_order_relaxed);
        return true;
    }
    std::atomic<bool> armed_{false}, requested_{false}, fired_{false};
    std::function<bool()> poll_;
    std::thread::id owner_;
    Clock::time_point last_poll_{};
    unsigned calls_ = 0;
};
