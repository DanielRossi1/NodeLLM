#pragma once
#include "llama.h"
#include "kv-cache-types.hpp"

// Flash attention is set explicitly, never left to llama.cpp's AUTO, which turns it on whenever the CPU backend supports it.
// Measured on SM-A528B (Cortex-A78, 4 threads, ubatch 256, Qwen3.5-2B Q4_K_M, 2026-12-02): CPU flash attention cost 12%
// prompt throughput at depth 0 and 19% at depth 4096, and up to 9% decode, while disabling it adds at most ~35 MiB of
// compute buffer at a 32K context. Quantized V caches still require it. The streamed-batch planner assumes the same rule.
inline llama_flash_attn_type flash_attention_type_for_kv(int cache_type) {
    return kv_cache_type_quantized(cache_type) ? LLAMA_FLASH_ATTN_TYPE_ENABLED : LLAMA_FLASH_ATTN_TYPE_DISABLED;
}
