// Host check: unquantized KV caches must request flash attention DISABLED explicitly (AUTO enables it on the CPU backend).
#include "flash-attention-policy.hpp"
#include <cassert>
#include <cstdio>
#include <initializer_list>

int main() {
    for (int type : {static_cast<int>(GGML_TYPE_F32), static_cast<int>(GGML_TYPE_F16), static_cast<int>(GGML_TYPE_BF16)})
        assert(flash_attention_type_for_kv(type) == LLAMA_FLASH_ATTN_TYPE_DISABLED);
    for (int type : {static_cast<int>(GGML_TYPE_Q4_0), static_cast<int>(GGML_TYPE_Q4_1), static_cast<int>(GGML_TYPE_Q5_0),
                     static_cast<int>(GGML_TYPE_Q5_1), static_cast<int>(GGML_TYPE_Q8_0), static_cast<int>(GGML_TYPE_IQ4_NL)})
        assert(flash_attention_type_for_kv(type) == LLAMA_FLASH_ATTN_TYPE_ENABLED);
    assert(flash_attention_type_for_kv(-1) == LLAMA_FLASH_ATTN_TYPE_DISABLED);
    std::puts("Flash attention policy checks passed");
    return 0;
}
