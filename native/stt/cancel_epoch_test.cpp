// Pure unit check of CancelEpoch semantics with a real mutex-serialized slot (no whisper needed). Run by tools/build-stt.sh host.
#include "cancel_epoch.h"
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <mutex>
#include <thread>

#define CHECK(cond) do { if (!(cond)) { std::fprintf(stderr, "FAILED: %s (line %d)\n", #cond, __LINE__); std::exit(1); } } while (0)

int main() {
    CancelEpoch epoch;
    std::mutex slot;
    std::mutex gate; std::condition_variable signal;
    bool aHolds = false, bSubmitted = false, cancelIssued = false;
    bool aSawCancel = false, bSawCancel = false;

    // Cancel before B is submitted must not cancel B.
    epoch.cancel();
    auto early = epoch.submit();
    CHECK(!early.cancelled());

    std::thread a([&] {
        auto ticket = epoch.submit();
        std::lock_guard<std::mutex> run(slot);
        { std::lock_guard<std::mutex> g(gate); aHolds = true; } signal.notify_all();
        { std::unique_lock<std::mutex> g(gate); signal.wait(g, [&] { return cancelIssued; }); }
        aSawCancel = ticket.cancelled();
    });
    { std::unique_lock<std::mutex> g(gate); signal.wait(g, [&] { return aHolds; }); }
    std::thread b([&] {
        auto ticket = epoch.submit();  // submitted while A runs, then queued behind it on the slot
        { std::lock_guard<std::mutex> g(gate); bSubmitted = true; } signal.notify_all();
        std::lock_guard<std::mutex> run(slot);
        bSawCancel = ticket.cancelled();
    });
    { std::unique_lock<std::mutex> g(gate); signal.wait(g, [&] { return bSubmitted; }); }
    epoch.cancel();  // while B waits on the slot behind A
    { std::lock_guard<std::mutex> g(gate); cancelIssued = true; } signal.notify_all();
    a.join(); b.join();
    CHECK(aSawCancel);
    CHECK(bSawCancel);
    CHECK(early.cancelled());  // an earlier submission is cancelled by the later cancel too
    CHECK(!epoch.submit().cancelled());  // a job submitted after the cancel is unaffected
    std::puts("cancel epoch checks passed");
    return 0;
}
