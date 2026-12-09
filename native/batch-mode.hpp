#pragma once
// Added by batch-invariant-8bb3cf0.patch (ggml-cpu.h); declared here so host tests need no patched headers.
extern "C" void ggml_cpu_set_invariant_rows(int rows);
extern "C" int ggml_cpu_get_invariant_rows(void);
#include <cstring>

// Batch mode of the CPU kernels (native/patches/batch-invariant-8bb3cf0.patch, neon-wide-8bb3cf0.patch).
//  INVARIANT (default, exact): a token's logits are bit-identical alone and inside a verification batch of up to 64 rows,
//    so speculative decoding is lossless against plain greedy decoding.
//  FAST (opt-in per request): tinyBLAS for >= 8 rows, split-KV flash attention, and one float step per super-block in the
//    K-quant tiles. Faster for verify batches and long contexts, but a row may round differently in a batch than alone:
//    speculative output can then differ from plain greedy by a rounding-level logit change (measured KL in
//    build/x10/p-kernels/REPORT.txt). The mode is process-wide and read per matmul: switch it only between requests.
enum class BatchMode { Invariant, Fast };

inline constexpr int kInvariantBatchRows = 64;  // same value as the patch default

inline int batch_mode_rows(BatchMode mode) { return mode == BatchMode::Fast ? 0 : kInvariantBatchRows; }

/** "fast" selects FAST; anything else (including null) is the exact default, never an error. */
inline BatchMode parse_batch_mode(const char *text) {
    return text && std::strcmp(text, "fast") == 0 ? BatchMode::Fast : BatchMode::Invariant;
}

inline void apply_batch_mode(BatchMode mode) { ggml_cpu_set_invariant_rows(batch_mode_rows(mode)); }

/** Selects `mode` for one request and restores the previous mode afterwards. */
class BatchModeScope {
public:
    explicit BatchModeScope(BatchMode mode) : previous_(ggml_cpu_get_invariant_rows()) { apply_batch_mode(mode); }
    ~BatchModeScope() { ggml_cpu_set_invariant_rows(previous_); }
    BatchModeScope(const BatchModeScope &) = delete;
    BatchModeScope &operator=(const BatchModeScope &) = delete;
private:
    int previous_;
};
