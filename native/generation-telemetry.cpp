#include "generation-telemetry.hpp"
#include <algorithm>
#include <cstdint>
#include <cstdio>

static int clamp_count(uint64_t value) { return static_cast<int>(std::min<uint64_t>(value, INT32_MAX)); }

FaultCounts count_major_faults(const FaultPhases &phases, const PageFaults &ended) {
    const PhaseMajorFaults split = split_major_faults(phases.planned, phases.prefilled, phases.prefill_finished, ended);
    const uint64_t total = ended.major >= phases.start.major ? ended.major - phases.start.major : 0;
    return FaultCounts{clamp_count(total), clamp_count(split.prefill), clamp_count(split.decode)};
}

std::string fault_phase_line(const FaultCounts &counts, const ResidentMemory &resident) {
    constexpr double kMebibyte = 1048576.0;
    char text[256];
    std::snprintf(text, sizeof text, "faults major total=%d prefill=%d decode=%d rssFile=%.0fMiB rssAnon=%.0fMiB",
                  counts.total, counts.prefill, counts.decode, resident.file_bytes / kMebibyte, resident.anon_bytes / kMebibyte);
    return text;
}
