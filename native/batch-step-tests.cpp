// Host tests of the continuous-batching step rules (batch-step.hpp); no model needed.
#include "batch-step.hpp"
#include <cstdio>
#include <cstdlib>

static int failures = 0;
static void check(bool condition, const char *name) {
    if (!condition) { std::fprintf(stderr, "FAIL %s\n", name); ++failures; }
}

int main() {
    // Planning without a budget: decode lanes first (master first), then prompt pieces in order while the batch has room.
    using Plan = std::vector<StepTake>;
    auto sizes = [](const Plan &plan) { std::vector<long> out; for (const auto &take : plan) out.push_back(static_cast<long>(take.index) * 1000 + take.count); return out; };
    std::vector<StepCandidate> pending{{1, false, true, 0}, {1, false, true, 1}, {64, true, false, 2}, {200, false, false, 3}};
    auto chosen = plan_step(pending, 256, -1);
    check(sizes(chosen) == std::vector<long>{1, 1001, 2064}, "decodes first, master chunk next; 200 does not fit");
    chosen = plan_step({{300, false, false, 0}, {1, false, true, 1}}, 256, -1);
    check(sizes(chosen) == std::vector<long>{1001}, "decode first; the oversized piece waits");
    chosen = plan_step({{250, false, false, 0}, {10, false, false, 1}, {6, false, false, 2}}, 256, -1);
    check(sizes(chosen) == std::vector<long>{250, 2006}, "a later smaller piece fills the remaining room");
    check(plan_step({}, 256, -1).empty(), "nothing pending");
    chosen = plan_step({{100, true, false, 0}, {1, false, true, 1}}, 256, -1);
    check(sizes(chosen) == std::vector<long>{1001, 100}, "a master prompt piece does not delay a client decode token");

    // Planning with a prefill budget while a lane decodes: pieces are cut, the decode token always rides.
    chosen = plan_step({{1, false, true, 0}, {200, false, false, 1}}, 256, 40);
    check(sizes(chosen) == std::vector<long>{1, 1040}, "partial take of 40 prompt tokens");
    chosen = plan_step({{1, false, true, 0}, {30, false, false, 1}, {50, false, false, 2}}, 256, 40);
    check(sizes(chosen) == std::vector<long>{1, 1030, 2010}, "budget shared across pieces in order");
    chosen = plan_step({{200, false, false, 0}, {300, false, false, 1}}, 256, 40);
    check(sizes(chosen) == std::vector<long>{200}, "no decode lane: the budget does not apply");
    chosen = plan_step({{1, false, true, 0}, {200, false, false, 1}}, 64, 500);
    check(sizes(chosen) == std::vector<long>{1, 1063}, "budget above n_batch is capped by the room");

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
