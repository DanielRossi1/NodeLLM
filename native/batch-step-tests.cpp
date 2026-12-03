// Host tests of the continuous-batching step rules (batch-step.hpp); no model needed.
#include "batch-step.hpp"
#include <cstdio>
#include <cstdlib>

static int failures = 0;
static void check(bool condition, const char *name) {
    if (!condition) { std::fprintf(stderr, "FAIL %s\n", name); ++failures; }
}

int main() {
    // Packing: the master lane first, then submission order, while the batch has room.
    std::vector<StepCandidate> pending{{1, false, 0}, {1, false, 1}, {64, true, 2}, {200, false, 3}};
    auto chosen = pack_step(pending, 256);
    check(chosen.size() == 3 && chosen[0] == 2 && chosen[1] == 0 && chosen[2] == 1, "master first, then order; 200 does not fit");
    chosen = pack_step({{300, false, 0}, {1, false, 1}}, 256);
    check(chosen.size() == 1 && chosen[0] == 0, "the first submission is always taken");
    chosen = pack_step({{250, false, 0}, {10, false, 1}, {6, false, 2}}, 256);
    check(chosen.size() == 2 && chosen[1] == 2, "a later smaller submission fills the remaining room");
    check(pack_step({}, 256).empty(), "nothing pending");

    // Gathering: every member waiting, or the window elapsed for the oldest submission.
    check(gather_complete(3, 3, 0, 3000), "all members waiting");
    check(!gather_complete(2, 3, 100, 3000), "one member still busy inside the window");
    check(gather_complete(2, 3, 3000, 3000), "window elapsed");
    check(!gather_complete(0, 0, 9999, 3000), "nothing waiting never steps");
    check(gather_complete(1, 0, 0, 3000), "a submission without members steps at once");

    // Prompt chunks: the full batch alone, a quarter (at least 32) when others decode.
    check(prefill_chunk(256, 1) == 256 && prefill_chunk(256, 0) == 256, "alone: whole batch");
    check(prefill_chunk(256, 2) == 64 && prefill_chunk(512, 4) == 128, "shared: quarter");
    check(prefill_chunk(64, 3) == 32 && prefill_chunk(32, 3) == 32, "shared: at least 32 tokens, never above n_batch");

    // Lane reuse: common prefix, one token always decoded, no cut for recurrent/sliding caches.
    const std::vector<int> kept{1, 2, 3, 4};
    check(lane_reuse(kept, std::vector<int>{1, 2, 3, 4, 5, 6}, false) == 4, "extension reused even without cuts");
    check(lane_reuse(kept, std::vector<int>{1, 2, 9, 9}, true) == 2, "divergence cut when truncatable");
    check(lane_reuse(kept, std::vector<int>{1, 2, 9, 9}, false) == 0, "divergence not reused without cuts");
    check(lane_reuse(kept, std::vector<int>{1, 2, 3, 4}, true) == 3, "identical prompt keeps one token to decode");
    check(lane_reuse(kept, std::vector<int>{1, 2, 3, 4}, false) == 0, "identical prompt needs a cut");
    check(lane_reuse(std::vector<int>{}, std::vector<int>{1}, false) == 0, "empty lane");

    // Meter: sampled tokens per second over the window.
    StepMeter meter;
    check(meter.outputs_per_second() == 0, "no step yet");
    meter.record(4, 4, 100);
    meter.record(68, 4, 300);
    check(meter.outputs_per_second() == 20 && meter.steps() == 2 && meter.total_tokens() == 72, "8 tokens in 400 ms");
    for (int i = 0; i < 40; ++i) meter.record(2, 2, 100);
    check(meter.outputs_per_second() == 20 && meter.max_outputs() == 4 && meter.total_outputs() == 88, "window of 32 steps");

    if (failures) return EXIT_FAILURE;
    std::puts("batch step checks passed");
    return EXIT_SUCCESS;
}
