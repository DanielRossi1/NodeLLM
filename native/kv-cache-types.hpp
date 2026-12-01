#pragma once
#include "ggml.h"

// KV cache types the adapter accepts for K and V. The ids are the ggml_type values of core KvCacheMode.ggmlType;
// core/KvFormatRules decides per model. Quantized types need flash attention (engine-memory.cpp enables it).
inline bool kv_cache_type_accepted(int type) {
    switch (type) {
        case GGML_TYPE_F32: case GGML_TYPE_F16: case GGML_TYPE_BF16:
        case GGML_TYPE_Q4_0: case GGML_TYPE_Q4_1: case GGML_TYPE_Q5_0: case GGML_TYPE_Q5_1:
        case GGML_TYPE_Q8_0: case GGML_TYPE_IQ4_NL:
            return true;
        default:
            return false;
    }
}

inline bool kv_cache_type_quantized(int type) {
    return kv_cache_type_accepted(type) && type != GGML_TYPE_F32 && type != GGML_TYPE_F16 && type != GGML_TYPE_BF16;
}
