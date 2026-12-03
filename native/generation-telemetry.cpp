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

std::string prefill_line(int decoded_tokens, int reused_tokens, int prefill_ms) {
    const double rate = decoded_tokens > 0 && prefill_ms > 0 ? decoded_tokens * 1000.0 / prefill_ms : 0.0;
    char text[128];
    std::snprintf(text, sizeof text, "prefill tokens=%d reused=%d ms=%d rate=%.1f t/s", decoded_tokens, reused_tokens, prefill_ms, rate);
    return text;
}

std::string decode_line(int generated_tokens, int decode_ms) {
    const double rate = generated_tokens > 0 && decode_ms > 0 ? generated_tokens * 1000.0 / decode_ms : 0.0;
    char text[96];
    std::snprintf(text, sizeof text, "decode tokens=%d ms=%d rate=%.1f t/s", generated_tokens, decode_ms, rate);
    return text;
}
