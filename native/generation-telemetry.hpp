#pragma once
// Page-fault phases of one generation (diagnostic only): the counts stored in GenerationStats and the log line.
#include "page-faults.hpp"
#include <cstdint>
#include <string>

/** Marks taken during one request: [start] before the prefix plan, [planned] after it, [prefilled] after prompt decode. */
struct FaultPhases {
    PageFaults start, planned, prefilled;
    bool prefill_finished = false;
};

/** Counts clamped to int, as GenerationStats stores them; [total] covers the whole request, plan included. */
struct FaultCounts {
    int total = 0, prefill = 0, decode = 0;
};

FaultCounts count_major_faults(const FaultPhases &phases, const PageFaults &ended);

/** One log line: "faults major total=… prefill=… decode=… rssFile=…MiB rssAnon=…MiB" (RSS of the process now). */
std::string fault_phase_line(const FaultCounts &counts, const ResidentMemory &resident);

/** One log line per prompt: "prefill tokens=… reused=… ms=… rate=… t/s" (decoded tokens only; rate 0 when unmeasured). */
std::string prefill_line(int decoded_tokens, int reused_tokens, int prefill_ms);

/** One log line per answer: "decode tokens=… ms=… rate=… t/s" (generated tokens over the time after the prompt). */
std::string decode_line(int generated_tokens, int decode_ms);
