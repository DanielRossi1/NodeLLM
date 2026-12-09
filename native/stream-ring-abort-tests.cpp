// Host test: a cancel reaches a compute thread that waits for a slow storage read. block_begin wakes every
// StreamRing::kAbortPollMs, asks the abort check, throws DecodeAborted, and the next sweep restarts from a clean ring.
// Build: g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native native/stream-ring-abort-tests.cpp native/stream-ring.cpp
#include "stream-ring.hpp"
#include "abort-signal.hpp"
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <thread>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", message); std::exit(1); }
}

int main() {
    using Clock = std::chrono::steady_clock;
    std::atomic<bool> release{false};
    std::atomic<int> loads{0};
    StreamRing ring(2, {true, true, true}, [&](int, size_t) {  // a "read" that takes until released (a stalled UFS)
        while (!release) std::this_thread::sleep_for(std::chrono::milliseconds(1));
        ++loads;
        return uint64_t{1000};
    });
    std::atomic<bool> cancel{false};
    ring.set_abort_check([&] { return cancel.load(); });
    std::thread canceller([&] { std::this_thread::sleep_for(std::chrono::milliseconds(60)); cancel = true; });
    const auto start = Clock::now();
    bool aborted = false;
    try { ring.block_begin(0); } catch (const DecodeAborted &) { aborted = true; }
    const auto waited = std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - start).count();
    canceller.join();
    expect(aborted, "the wait ended with DecodeAborted");
    expect(waited >= 55 && waited < 60 + 3 * StreamRing::kAbortPollMs, "cancel latency stays within a few polling intervals");
    // Without an abort check the same wait is not interrupted; after the storage recovers the sweep restarts clean.
    ring.set_abort_check(nullptr);
    release = true;
    for (int layer = 0; layer < 3; ++layer) { ring.block_begin(layer); ring.block_end(layer); }
    expect(loads >= 3, "the restarted sweep loaded its blocks");
    std::printf("stream ring abort tests passed (cancel latency %lld ms for a 60 ms request)\n", static_cast<long long>(waited) - 60);
    return 0;
}
