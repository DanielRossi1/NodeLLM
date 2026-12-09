// Host check: flash attention is decided explicitly (AUTO enables it on the CPU backend), V type first, scores size second.
#include "flash-attention-policy.hpp"
#include <cassert>
#include <cstdio>
#include <initializer_list>

int main() {
    for (int type : {static_cast<int>(GGML_TYPE_F32), static_cast<int>(GGML_TYPE_F16), static_cast<int>(GGML_TYPE_BF16), -1})
        assert(decide_flash_attention(type, 8, 256, 4096, false).type == LLAMA_FLASH_ATTN_TYPE_DISABLED);
    for (int type : {static_cast<int>(GGML_TYPE_Q4_0), static_cast<int>(GGML_TYPE_Q4_1), static_cast<int>(GGML_TYPE_Q5_0),
                     static_cast<int>(GGML_TYPE_Q5_1), static_cast<int>(GGML_TYPE_Q8_0), static_cast<int>(GGML_TYPE_IQ4_NL)})
        assert(decide_flash_attention(type, 8, 256, 4096, false).type == LLAMA_FLASH_ATTN_TYPE_ENABLED);
    // Guard: kq = 4 * 8 * 256 * 16384 = 128 MiB exactly (not above), 4 * 8 * 256 * 16385 -> padded 16416 (above).
    assert(kq_scores_bytes(8, 256, 16384) == kFlashScoresThresholdBytes);
    assert(decide_flash_attention(GGML_TYPE_F16, 8, 256, 16384, true).type == LLAMA_FLASH_ATTN_TYPE_DISABLED);
    assert(decide_flash_attention(GGML_TYPE_F16, 8, 256, 16385, true).type == LLAMA_FLASH_ATTN_TYPE_ENABLED);
    assert(decide_flash_attention(GGML_TYPE_F16, 8, 256, 32768, false).type == LLAMA_FLASH_ATTN_TYPE_DISABLED); // opt-in only
    assert(decide_flash_attention(GGML_TYPE_F16, 16, 512, 32768, true).type == LLAMA_FLASH_ATTN_TYPE_ENABLED);
    // Asymmetric K8/V16 (K quantized, V F16) stays unfused; K8/V8 and K8/V4 need flash attention through their V type.
    assert(decide_flash_attention(GGML_TYPE_F16, 8, 256, 4096, false).type == LLAMA_FLASH_ATTN_TYPE_DISABLED);
    assert(decide_flash_attention(GGML_TYPE_Q4_0, 8, 256, 4096, false).type == LLAMA_FLASH_ATTN_TYPE_ENABLED);
    std::puts("Flash attention policy checks passed");
    return 0;
}
