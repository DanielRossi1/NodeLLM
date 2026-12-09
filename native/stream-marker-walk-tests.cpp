// Host test for the streaming marker walk. Build: g++ -std=c++17 -Wall -Wextra -Werror -I native native/stream-marker-walk-tests.cpp
#include "stream-marker-walk.hpp"
#include <cstdio>
#include <cstdlib>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", message); std::exit(1); }
}

template <typename F> static bool throws(F &&function) {
    try { function(); } catch (const std::runtime_error &) { return true; }
    return false;
}

int main() {
    StreamMarkerWalk walk(3);
    expect(!walk.complete() && walk.sweeps() == 0, "nothing walked yet");
    for (int sweep = 1; sweep <= 2; ++sweep) {
        for (int layer = 0; layer < 3; ++layer) { walk.marker(layer); walk.ring_read(layer); }
        expect(walk.complete() && walk.sweeps() == sweep, "a full sweep is complete and sweeps accumulate (ubatches)");
    }
    walk.reset();
    expect(!walk.complete(), "reset forgets the previous decode");
    expect(throws([&] { walk.marker(1); }), "a skipped marker 0 is refused");
    walk.reset(); walk.marker(0); walk.marker(1);
    expect(!walk.complete(), "stopping before the last marker is incomplete");
    expect(throws([&] { walk.marker(1); }), "a repeated marker is refused");
    expect(throws([&] { walk.marker(0); }), "marker 0 before the sweep ended is refused");
    walk.reset(); walk.marker(0);
    expect(throws([&] { walk.ring_read(1); }), "reading block 1 before its marker is refused");
    expect(throws([&] { walk.ring_read(-1); }), "an unparsable ring tensor is refused");
    walk.marker(1);
    expect(throws([&] { walk.ring_read(0); }), "reading a recycled block is refused");
    walk.reset();
    expect(throws([&] { walk.ring_read(0); }), "no ring tensor may be read before marker 0");
    bool invalid = false;
    try { StreamMarkerWalk none(0); } catch (const std::invalid_argument &) { invalid = true; }
    expect(invalid, "zero blocks is invalid");
    std::puts("stream marker walk tests passed");
    return 0;
}
