// Host test: fault phases of one request (plan, prefill, decode) and the per-generation log line.
// Build: g++ -std=c++17 -Wall -Wextra -Werror -I native native/generation-telemetry-tests.cpp native/generation-telemetry.cpp native/page-faults.cpp
#include "generation-telemetry.hpp"
#include <cstdio>
#include <cstdlib>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", message); std::exit(1); }
}

int main() {
    // Start 10, plan restore ends at 14, prefill ends at 30, request ends at 36: restore 4, prefill 16, decode 6.
    FaultPhases phases;
    phases.start = {0, 10}; phases.planned = {0, 14}; phases.prefilled = {0, 30}; phases.prefill_finished = true;
    const FaultCounts counts = count_major_faults(phases, PageFaults{0, 36});
    expect(counts.total == 26 && counts.prefill == 16 && counts.decode == 6, "phases sum to the restore-inclusive total");
    // Cancelled during prefill: everything after the plan counts as prefill and decode stays zero.
    FaultPhases cancelled;
    cancelled.start = {0, 10}; cancelled.planned = {0, 14};
    const FaultCounts early = count_major_faults(cancelled, PageFaults{0, 20});
    expect(early.total == 10 && early.prefill == 6 && early.decode == 0, "cancelled prefill has no decode faults");
    // A counter that moves backwards (unreadable later) never produces a negative count.
    expect(count_major_faults(phases, PageFaults{0, 5}).total == 0, "backwards counter clamps to zero");
    const std::string line = fault_phase_line(counts, ResidentMemory{1572864ull, 2097152ull});
    expect(line == "faults major total=26 prefill=16 decode=6 rssFile=2MiB rssAnon=2MiB", line.c_str());
    const std::string prefill = prefill_line(512, 1173, 8000);
    expect(prefill == "prefill tokens=512 reused=1173 ms=8000 rate=64.0 t/s", prefill.c_str());
    expect(prefill_line(0, 900, 0) == "prefill tokens=0 reused=900 ms=0 rate=0.0 t/s", "fully reused prompt has no rate");
    expect(decode_line(115, 10000) == "decode tokens=115 ms=10000 rate=11.5 t/s", "decode line");
    expect(decode_line(0, 0) == "decode tokens=0 ms=0 rate=0.0 t/s", "empty answer has no rate");
    std::puts("generation telemetry tests passed");
    return 0;
}
