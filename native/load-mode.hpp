#pragma once
// How a load keeps its weights: the native decision, reported to logcat, to the runtime diagnostics and to the UI.
#include <cstdint>
#include <cstdio>
#include <string>

enum class LoadMode : int64_t { Unknown = 0, Resident = 1, PlainMmap = 2, BlockStream = 3, ExpertMap = 4 };

/** Stable names shared with NativeLoadSummary.kt (index = LoadMode value). */
inline const char *load_mode_name(LoadMode mode) {
    switch (mode) {
        case LoadMode::Resident: return "RESIDENT";
        case LoadMode::PlainMmap: return "PLAIN_MMAP";
        case LoadMode::BlockStream: return "BLOCK_STREAM";
        case LoadMode::ExpertMap: return "EXPERT_MAP";
        default: return "UNKNOWN";
    }
}

/** One log line with the decision and its numbers; sizes are printed in MiB. */
inline std::string load_decision_line(LoadMode mode, uint64_t budget_bytes, uint64_t resident_bytes, uint64_t mapped_bytes,
                                      uint64_t ring_slots, uint64_t slot_bytes) {
    constexpr double kMebibyte = 1048576.0;
    char text[256];
    std::snprintf(text, sizeof text, "load mode=%s budget=%.0fMiB resident=%.0fMiB mapped_experts=%.0fMiB ring=%llux%.0fMiB",
                  load_mode_name(mode), budget_bytes / kMebibyte, resident_bytes / kMebibyte, mapped_bytes / kMebibyte,
                  static_cast<unsigned long long>(ring_slots), slot_bytes / kMebibyte);
    return text;
}

/** One log line before llama loads the model: the requested mode and the mapping flags it receives (logcat, A/B runs). */
inline std::string load_request_line(LoadMode mode, bool use_mmap, bool mmap_prefetch) {
    char text[160];
    std::snprintf(text, sizeof text, "load request: mode=%s use_mmap=%d mmap_prefetch=%d", load_mode_name(mode), use_mmap ? 1 : 0,
                  mmap_prefetch ? 1 : 0);
    return text;
}
