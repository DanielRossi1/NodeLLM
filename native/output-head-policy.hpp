#pragma once
#include <cstdlib>

// Two-pass output layer (native/patches/two-pass-head-8bb3cf0.patch): a q2_K copy of a tied output matrix scores the
// vocabulary, the top 1024 logits are recomputed from the original rows. SM-A528B, Qwen3.5-2B Q4_K_M: decode
// 9.97 -> 11.53 t/s, mean KL 5.6e-3 against the exact head, about 167 MB extra RAM. Models without a tied head are
// unaffected. Resident loads only: streaming runs on a tight RAM budget.
inline const char *output_head_coarse_type(bool streaming) { return streaming ? nullptr : "q2_K"; }

// Rows per batch that still use the coarse head. Speculative verification needs every row of a verify batch (draft
// + 1) to take the same path as a single-token decode, or greedy output diverges (batch-invariant-8bb3cf0.patch keeps
// ggml itself row-invariant up to 64 rows). Matches GGML_CPU_INVARIANT_ROWS; prompt prefill batches are larger.
inline constexpr const char *kOutputHeadInvariantRows = "64";

// llama.cpp reads the choice when the model is loaded.
inline void apply_output_head_policy(bool streaming) {
    if (const char *type = output_head_coarse_type(streaming)) {
        setenv("LLAMA_TWO_PASS_HEAD", type, 1);
        setenv("LLAMA_TWO_PASS_MAX_ROWS", kOutputHeadInvariantRows, 1);
    } else {
        unsetenv("LLAMA_TWO_PASS_HEAD");
        unsetenv("LLAMA_TWO_PASS_MAX_ROWS");
    }
}
