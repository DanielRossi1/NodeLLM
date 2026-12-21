// Host check for the KV type allowlist; ids must match core KvCacheMode.ggmlType (core/KvFormatChecks.kt).
#include "kv-cache-types.hpp"
#include <cassert>
#include <cstdio>
#include <initializer_list>

int main() {
    for (int type : {static_cast<int>(GGML_TYPE_F32), static_cast<int>(GGML_TYPE_F16), static_cast<int>(GGML_TYPE_BF16), static_cast<int>(GGML_TYPE_Q4_0),
                     static_cast<int>(GGML_TYPE_Q4_1), static_cast<int>(GGML_TYPE_Q5_0), static_cast<int>(GGML_TYPE_Q5_1), static_cast<int>(GGML_TYPE_Q8_0),
                     static_cast<int>(GGML_TYPE_IQ4_NL)})
        assert(kv_cache_type_accepted(type));
    for (int type : {static_cast<int>(GGML_TYPE_Q2_K), static_cast<int>(GGML_TYPE_Q4_K), static_cast<int>(GGML_TYPE_IQ4_XS), static_cast<int>(GGML_TYPE_Q8_1), static_cast<int>(GGML_TYPE_I32), -1})
        assert(!kv_cache_type_accepted(type));
    assert(!kv_cache_type_quantized(GGML_TYPE_F16) && !kv_cache_type_quantized(GGML_TYPE_BF16) && !kv_cache_type_quantized(GGML_TYPE_F32));
    assert(kv_cache_type_quantized(GGML_TYPE_Q4_0) && kv_cache_type_quantized(GGML_TYPE_IQ4_NL));
    // BF16 is refused without hardware support (Cortex-A78), accepted with it; the other types do not depend on caps.
    assert(!kv_cache_type_accepted(GGML_TYPE_BF16, CpuCaps{false}) && kv_cache_type_accepted(GGML_TYPE_BF16, CpuCaps{true}));
    assert(kv_cache_type_accepted(GGML_TYPE_F16, CpuCaps{false}) && kv_cache_type_accepted(GGML_TYPE_Q8_0, CpuCaps{false}));
    assert((KvChoice{}.symmetric_f16() && !KvChoice{GGML_TYPE_Q8_0, GGML_TYPE_F16}.symmetric_f16()));
    std::puts("KV cache type checks passed");
    return 0;
}
