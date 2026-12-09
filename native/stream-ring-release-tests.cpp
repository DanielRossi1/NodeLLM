// Host test: finish_sweep (called at the result node, after the last block) releases the last block's slot, so the reader
// fills the ring a full slot-count ahead while the post layers (output head) still compute.
// Build: g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native native/stream-ring-release-tests.cpp native/stream-ring.cpp
#include "stream-ring.hpp"
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <thread>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", message); std::exit(1); }
}

int main() {
    std::atomic<int> loads{0};
    StreamRing ring(3, {true, true, true}, [&](int, size_t) { ++loads; return uint64_t{1}; });
    for (int layer = 0; layer < 3; ++layer) { ring.block_begin(layer); ring.block_end(layer); }
    ring.finish_sweep();
    // Ids 0..2 are computed; the reader may now fill ids 3, 4 and 5 (the three slots, all free) and no further.
    for (int i = 0; i < 500 && loads < 6; ++i) std::this_thread::sleep_for(std::chrono::milliseconds(2));
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
    expect(loads == 6, "after the last block, the reader fills all three slots ahead (ids 3, 4, 5)");
    expect(ring.stats().passes == 1, "the sweep is counted");
    std::puts("stream ring release tests passed");
    return 0;
}
