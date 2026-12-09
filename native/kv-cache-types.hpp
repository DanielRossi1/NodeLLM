#pragma once
#include "ggml.h"
#if defined(__aarch64__) && defined(__linux__)
#include <sys/auxv.h>
#endif

// KV cache types the adapter accepts for K and V. The ids are the ggml_type values of core KvCacheMode.ggmlType;
// core/KvFormatRules decides per model. Quantized types need flash attention (flash-attention-policy.hpp).

/** CPU features that decide which KV types are worth accepting. BF16 arithmetic is ARMv8.6; a Cortex-A78 lacks it. */
struct CpuCaps {
    bool bf16 = false;
    static CpuCaps detect() {
        CpuCaps caps;
#if defined(__aarch64__) && defined(__linux__)
        caps.bf16 = (getauxval(AT_HWCAP2) & (1UL << 14)) != 0; // HWCAP2_BF16
#endif
        return caps;
    }
};

inline bool kv_cache_type_accepted(int type, const CpuCaps &caps) {
    switch (type) {
        case GGML_TYPE_BF16: return caps.bf16; // emulated BF16 would be slower than F16 and no smaller: refused
        case GGML_TYPE_F32: case GGML_TYPE_F16:
        case GGML_TYPE_Q4_0: case GGML_TYPE_Q4_1: case GGML_TYPE_Q5_0: case GGML_TYPE_Q5_1:
        case GGML_TYPE_Q8_0: case GGML_TYPE_IQ4_NL:
            return true;
        default:
            return false;
    }
}

/** Accepts BF16 as the layout check (host tests, the source allowlist); the load path calls the CpuCaps overload. */
inline bool kv_cache_type_accepted(int type) { return kv_cache_type_accepted(type, CpuCaps{true}); }

inline bool kv_cache_type_quantized(int type) {
    return kv_cache_type_accepted(type) && type != GGML_TYPE_F32 && type != GGML_TYPE_F16 && type != GGML_TYPE_BF16;
}

/** The K and V types of one load, with whether flash attention runs and why (engine-memory.cpp fills it at load). */
struct KvChoice {
    int type_k = GGML_TYPE_F16;
    int type_v = GGML_TYPE_F16;
    bool flash = false;
    const char *reason = "unquantized KV";
    bool symmetric_f16() const { return type_k == GGML_TYPE_F16 && type_v == GGML_TYPE_F16; }
};
