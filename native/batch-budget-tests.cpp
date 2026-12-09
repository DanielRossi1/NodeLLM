// Host tests of the timing rules (batch-budget.hpp) with explicit timestamps (no real clock, no threads).
#include "batch-budget.hpp"
#include <cstdio>
#include <cstdlib>

static int failures = 0;
static void check(bool condition, const char *name) {
    if (!condition) { std::fprintf(stderr, "FAIL %s\n", name); ++failures; }
}

int main() {
    // Gather window: twice the slowest turnaround inside [0.5 ms, clamp(15 % of a step, 3, 25 ms)].
    check(gather_window_us(0, 100000) == 15000, "no turnaround yet: the upper bound (15 % of 100 ms)");
    check(gather_window_us(1000, 100000) == 2000, "2 x 1 ms");
    check(gather_window_us(100, 100000) == 500, "floor 0.5 ms");
    check(gather_window_us(50000, 100000) == 15000, "capped by 15 % of the step");
    check(gather_window_us(50000, 10000) == 3000, "cap floor 3 ms");
    check(gather_window_us(50000, 1000000) == 25000, "cap ceiling 25 ms");

    // Turnaround: from the step's end for that lane to its next submission; the slowest lane counts; silent lanes expire.
    TurnaroundTracker tracker;
    check(tracker.max_turnaround_us(0) == 0, "nothing measured");
    tracker.step_done(1, 1000); tracker.submitted(1, 1400);
    tracker.step_done(2, 1000); tracker.submitted(2, 3000);
    check(tracker.max_turnaround_us(3000) == 2000, "slowest lane");
    tracker.submitted(2, 9000); // no step_done in between: not a sample
    check(tracker.max_turnaround_us(3000) == 2000, "a submission without a finished step is ignored");
    tracker.step_done(2, 4000); tracker.submitted(2, 4400);
    check(tracker.max_turnaround_us(4400) > 400 && tracker.max_turnaround_us(4400) < 2000, "EMA moves toward the new sample");
    check(tracker.max_turnaround_us(3000000) == 0, "stale lanes are ignored");
    tracker.step_done(-1, 0); tracker.submitted(99, 0);

    // Cost model: T0[D] from decode-only steps, t_p from the excess of mixed steps, budget = T0 x kappa / t_p in multiples of 8.
    StepCostModel model;
    check(model.prefill_budget(2, false, 256) == -1, "unmeasured");
    model.record(2, 0, 100);
    check(model.prefill_budget(2, false, 256) == -1, "T0 known, t_p unknown");
    model.record(0, 64, 640); // pure prefill: 10 ms per token upper bound
    check(model.prefill_budget(2, false, 256) == 32 && model.prefill_budget(2, true, 256) == 32, "from the pure-prefill bound: 20 / 10 tokens, floored at 32");
    model.record(2, 50, 600); // mixed step: (600 - 100) / 50 = 10 ms per token
    model.record(2, 100, 600); // 5 ms per token
    check(model.token_ms() > 5 && model.token_ms() < 10, "mixed excess dominates");
    model.record(3, 0, 200);
    check(model.t0_for(3) == 200 && model.t0_for(1) == 100, "T0 by decode count, nearest measured for unseen counts");
    model.record(4, 8, 50); // faster than T0[4] = nearest 200: ignored
    StepCostModel fast;
    fast.record(1, 0, 100); fast.record(1, 10, 110); // 1 ms per token
    check(fast.prefill_budget(1, false, 256) == 200 && fast.prefill_budget(1, true, 256) == 96, "kappa 2: 200, kappa 1: 100 -> 96");
    check(fast.prefill_budget(1, false, 64) == 64 && fast.prefill_budget(0, false, 256) == -1, "capped by n_batch; no decode lane, no budget");
    StepCostModel tiny;
    tiny.record(1, 0, 10); tiny.record(1, 10, 1000);
    check(tiny.prefill_budget(1, true, 256) == 32 && tiny.prefill_budget(1, true, 16) == 16, "never below 32 tokens (or n_batch)");

    if (failures) return EXIT_FAILURE;
    std::puts("batch budget checks passed");
    return EXIT_SUCCESS;
}
