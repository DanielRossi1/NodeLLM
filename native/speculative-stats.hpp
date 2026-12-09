#pragma once
// Per-decoder diagnostics: accepted-length histogram (index = draft tokens accepted in one verify batch) and time split.
#include <cstdio>
#include <string>
#include <vector>

struct SpeculativeStats {
    std::vector<int> accepted_histogram = std::vector<int>(33, 0);
    double draft_ms = 0, verify_ms = 0, rollback_ms = 0;
    int batches = 0, empty_drafts = 0, relaxed_accepts = 0;

    // "batches=… empty_drafts=… accepted_histogram=k:count,… draft_ms=… verify_ms=… rollback_ms=…" (non-zero buckets only).
    std::string summary() const {
        std::string buckets;
        for (size_t i = 0; i < accepted_histogram.size(); ++i)
            if (accepted_histogram[i] > 0) buckets += (buckets.empty() ? "" : ",") + std::to_string(i) + ":" + std::to_string(accepted_histogram[i]);
        char times[96];
        std::snprintf(times, sizeof times, " draft_ms=%.1f verify_ms=%.1f rollback_ms=%.1f", draft_ms, verify_ms, rollback_ms);
        return "batches=" + std::to_string(batches) + " empty_drafts=" + std::to_string(empty_drafts) + " relaxed_accepts=" +
               std::to_string(relaxed_accepts) + " accepted_histogram=" + buckets + times;
    }
};
