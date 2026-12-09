#pragma once
#include "nodellm-options.h"
#include <cstddef>  // NULL in NODELLM_OPTIONS_INIT
#include <cstdint>

// Two-pass output layer (native/patches/two-pass-head-8bb3cf0.patch): a q2_K copy of a tied output matrix scores the
// vocabulary, the top 1024 logits are recomputed from the original rows. SM-A528B, Qwen3.5-2B Q4_K_M: decode
// 9.97 -> 11.53 t/s, mean KL 5.6e-3 against the exact head, about 167 MB extra RAM. Models without a tied head are
// unaffected. Resident loads only: streaming runs on a tight RAM budget.
inline const char *output_head_coarse_type(bool exact_head_only) { return exact_head_only ? nullptr : "q2_K"; }

// Rows per batch that still use the coarse head. Speculative verification needs every row of a verify batch (draft
// + 1) to take the same path as a single-token decode, or greedy output diverges (batch-invariant-8bb3cf0.patch keeps
// ggml itself row-invariant up to 64 rows). Matches GGML_CPU_INVARIANT_ROWS; prompt prefill batches are larger.
inline constexpr int kOutputHeadInvariantRows = 64;

// Engine options of one model load, passed in llama_model_params.options (zz-p2-options-no-env patch): the load never
// reads or writes the process environment. "0" turns the head off explicitly, even when a bench set the environment.
inline nodellm_options output_head_options(bool exact_head_only, int32_t mtp_draft_rows = -1) {
    nodellm_options options = NODELLM_OPTIONS_INIT;
    options.mtp_draft_rows = mtp_draft_rows;  // MTP draft head width (zz-p3 patch): -1 default, 0 full head
    const char *type = output_head_coarse_type(exact_head_only);
    options.two_pass_head = type ? type : "0";
    if (type) options.two_pass_max_rows = kOutputHeadInvariantRows;
    return options;
}
