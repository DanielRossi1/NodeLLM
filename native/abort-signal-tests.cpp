// Host check: the abort callback is immediate for request(), polls the Java predicate only on its owner thread, and
// honours the 25 ms interval; a disarmed signal never aborts.
#include "abort-signal.hpp"
#include <cassert>
#include <cstdio>

int main() {
    AbortSignal signal;
    assert(!AbortSignal::callback(&signal)); // never armed
    int polls = 0;
    bool cancel_now = false;
    signal.arm([&] { ++polls; return cancel_now; });
    for (int i = 0; i < 1000; ++i) assert(!AbortSignal::callback(&signal));
    assert(polls == 0); // all inside the first 25 ms: no JNI traffic
    std::this_thread::sleep_for(std::chrono::milliseconds(30));
    for (unsigned i = 0; i < AbortSignal::kNodesPerClockRead; ++i) assert(!AbortSignal::callback(&signal));
    assert(polls == 1);
    cancel_now = true;
    std::this_thread::sleep_for(std::chrono::milliseconds(30));
    bool stopped = false;
    for (unsigned i = 0; i < AbortSignal::kNodesPerClockRead && !stopped; ++i) stopped = AbortSignal::callback(&signal);
    assert(stopped && signal.fired() && signal.requested());
    // another thread only sees the atomic, and never touches the predicate
    signal.arm([&] { assert(false && "predicate used off the owner thread"); return true; });
    std::this_thread::sleep_for(std::chrono::milliseconds(30));
    std::thread worker([&] { for (int i = 0; i < 1000; ++i) assert(!AbortSignal::callback(&signal)); });
    worker.join();
    signal.request(); // immediate from any thread
    bool seen = false;
    std::thread other([&] { seen = AbortSignal::callback(&signal); });
    other.join();
    assert(seen && signal.fired());
    signal.arm(nullptr); // re-arming clears the previous request
    assert(!signal.requested() && !signal.fired() && !AbortSignal::callback(&signal));
    signal.request(); signal.disarm();
    assert(!AbortSignal::callback(&signal));
    std::puts("Abort signal checks passed");
    return 0;
}
