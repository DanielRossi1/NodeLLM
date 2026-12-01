// Host test: a prefill pass stops at the batch edge where cancellation is seen, and saves only at the boundary.
#include "prefill-batches.hpp"
#include <cstdio>
#include <cstdlib>
#include <vector>

namespace {
void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}

struct Trace { std::vector<size_t> decoded; std::vector<size_t> saves; };

// [cancel_after] is the number of cancellation polls that answer "keep going" (SIZE_MAX: never cancel).
PrefillPass run(size_t from, size_t end, size_t boundary, bool capture, size_t chunk, size_t cancel_after, Trace &trace) {
    size_t polls = 0;
    return run_prefill_batches(from, end, boundary, capture, chunk,
        [&] { return polls++ >= cancel_after; },
        [&](size_t offset, size_t count) { trace.decoded.push_back(offset); trace.decoded.push_back(count); },
        [&](size_t offset) { trace.saves.push_back(offset); });
}
} // namespace

int main() {
    const size_t never = static_cast<size_t>(-1);
    const size_t warm_chunk = 64;

    // 1. Warm-up (end = boundary) cancelled after two batches: stops at 128, nothing saved.
    Trace warm;
    auto pass = run(0, 200, 200, true, warm_chunk, 2, warm);
    expect(pass.cancelled && pass.decoded_to == 128, "warm-up cancelled at the second batch edge");
    expect(warm.saves.empty(), "a warm-up cancelled before the boundary saves no snapshot");
    expect(warm.decoded == (std::vector<size_t>{0, 64, 64, 64}), "warm-up batches are 64 tokens from offset 0");

    // 2. Cancellation seen before the first batch decodes nothing.
    Trace none;
    pass = run(0, 200, 200, true, warm_chunk, 0, none);
    expect(pass.cancelled && pass.decoded_to == 0 && none.decoded.empty(), "cancel before the first batch decodes nothing");

    // 3. Warm-up to the boundary without cancellation: one snapshot exactly at the boundary, then done.
    Trace full;
    pass = run(0, 200, 200, true, warm_chunk, never, full);
    expect(!pass.cancelled && pass.decoded_to == 200, "uncancelled warm-up reaches the boundary");
    expect(full.saves == (std::vector<size_t>{200}), "the snapshot is saved once, at the boundary");

    // 4. A real request (end = prompt length) crosses the boundary in batches aligned to it, saves once, then finishes.
    Trace request;
    pass = run(0, 300, 200, true, 512, never, request);
    expect(!pass.cancelled && pass.decoded_to == 300, "request prefill completes the prompt");
    expect(request.decoded == (std::vector<size_t>{0, 200, 200, 100}), "batches end at the boundary, then the rest");
    expect(request.saves == (std::vector<size_t>{200}), "the request saves its prefix at the boundary");

    // 5. Cancelled request after the boundary keeps its snapshot: the save already happened at 200.
    Trace late;
    pass = run(0, 300, 200, true, 512, 1, late);
    expect(pass.cancelled && pass.decoded_to == 200, "cancel after the boundary stops at the boundary");
    expect(late.saves == (std::vector<size_t>{200}), "the boundary snapshot is saved before the cancel");

    // 6. Without capture the boundary is ignored and no snapshot is written; resuming from a reused offset works.
    Trace plain;
    pass = run(64, 150, 0, false, 64, never, plain);
    expect(!pass.cancelled && pass.decoded_to == 150 && plain.saves.empty(), "no capture: no snapshot");
    expect(plain.decoded == (std::vector<size_t>{64, 64, 128, 22}), "batches resume from the reused offset");

    std::puts("Prefill batch checks passed: cancel stops at the next batch edge, snapshot only at the boundary");
    return 0;
}
