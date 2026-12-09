#pragma once
// Width of the MTP draft argmax (mtp-draft.cpp). The draft head may read only the first K rows of the tied output
// matrix (llama_model_mtp_draft_rows, llama patch zz-p3-mtp-draft-rows). Drafts only: the target verifies every token,
// so the width changes how often drafts are accepted, never the output.
#include <cstdint>

struct MtpDraftWidth {
    int32_t rows;       // rows scanned by the draft argmax and the confidence (the full vocabulary when not truncated)
    float step_cost;    // one MTP step in plain-decode units, the selector's cost model (draft-selector.hpp)
};

// `truncated` = llama_model_mtp_draft_rows(): 0 or >= vocab means the full head. Bench on the SM-A528B, 4 threads
// (bench, not app): a plain step 113.6 ms; the MTP step 36.9 ms with the full head (0.325), 8.2 ms with 16384 rows
// (0.072), 9.9 ms with 32768 rows (0.087). The cost is linear in the rows read: fixed NextN and graph part plus the head.
inline MtpDraftWidth mtp_draft_width(int32_t truncated, int32_t vocab) {
    constexpr float kFixedCost = 0.054f;  // NextN block and per-step overhead, plain-step units
    constexpr float kHeadCost = 0.271f;   // the full LM head, plain-step units
    const int32_t rows = truncated > 0 && truncated < vocab ? truncated : vocab;
    const float fraction = vocab > 0 ? static_cast<float>(rows) / static_cast<float>(vocab) : 1.0f;
    return {rows, kFixedCost + kHeadCost * fraction};
}
