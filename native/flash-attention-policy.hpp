#pragma once
#include "llama.h"
#include "kv-cache-types.hpp"
#include <cstdint>

// Flash attention is set explicitly, never left to llama.cpp's AUTO, which turns it on whenever the CPU backend supports it.
// Measured on SM-A528B (Cortex-A78, 4 threads, ubatch 256, Qwen3.5-2B Q4_K_M, 2026-12-02): CPU flash attention cost 12%
// prompt throughput at depth 0 and 19% at depth 4096, and up to 9% decode, while disabling it adds at most ~35 MiB of
// compute buffer at a 32K context. A quantized V cache requires it. The streamed-batch planner assumes the same rule.

/** Scores tensor KQ without flash attention: f32 x n_head x n_ubatch x n_ctx padded to 32 (llama-graph build_attn_mha). */
inline uint64_t kq_scores_bytes(uint32_t n_head, uint32_t n_ubatch, uint32_t n_ctx) {
    return 4ull * n_head * n_ubatch * ((static_cast<uint64_t>(n_ctx) + 31) / 32 * 32);
}

constexpr uint64_t kFlashScoresThresholdBytes = 128ull << 20;

struct FlashDecision { llama_flash_attn_type type; const char *reason; };

/**
 * Only the V type is an input: a quantized K alone runs unfused (KvFormat.flashRequired in core mirrors this rule).
 * V quantized: on, llama.cpp refuses the context otherwise. V unquantized: off, unless the memory guard is requested and the
 * unfused scores would exceed 128 MiB (16K-32K contexts), where off risks the allocation failure the guard exists for.
 * The guard is opt-in because fused and unfused attention round differently (default decode stays bit-identical).
 */
inline FlashDecision decide_flash_attention(int type_v, uint32_t n_head, uint32_t n_ubatch, uint32_t n_ctx, bool memory_guard) {
    if (kv_cache_type_quantized(type_v)) return {LLAMA_FLASH_ATTN_TYPE_ENABLED, "quantized V needs flash attention"};
    if (memory_guard && kq_scores_bytes(n_head, n_ubatch, n_ctx) > kFlashScoresThresholdBytes)
        return {LLAMA_FLASH_ATTN_TYPE_ENABLED, "unfused scores above 128 MiB"};
    return {LLAMA_FLASH_ATTN_TYPE_DISABLED, "unfused CPU attention is faster"};
}
