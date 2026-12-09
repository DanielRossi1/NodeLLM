// Regression for native/patches/fp16-dot-f32-8bb3cf0.patch. On the armv8.2_2+ CPU variants the stock GGML_F16_DOT_*
// macros accumulate F16 dot products in fp16, and MiniCPM5 MoE with an F16 KV cache then produced garbage from the first
// token (phone SM-A528B). The NEON/FP16 branch must widen to fp32 and sit before the generic fp16 fallback.
// Usage: fp16-dot-patch-tests <path to the patched ggml/src/ggml-cpu/simd-mappings.h>
#include <cstdio>
#include <fstream>
#include <sstream>
#include <string>

namespace {
int failures = 0;
void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAIL: %s\n", what); ++failures; }
}
}  // namespace

int main(int argc, char **argv) {
    if (argc != 2) { std::fprintf(stderr, "usage: %s simd-mappings.h\n", argv[0]); return 2; }
    std::ifstream file(argv[1]);
    std::stringstream buffer;
    buffer << file.rdbuf();
    const std::string source = buffer.str();
    expect(!source.empty(), "header readable");
    const auto branch = source.find("#elif defined(__ARM_NEON) && defined(__ARM_FEATURE_FP16_VECTOR_ARITHMETIC)\n\n// NodeLLM");
    const auto dots = source.find("// GGML_F16_DOT_*");
    const auto generic = source.find("#define GGML_F16_DOT_VEC            GGML_F16_VEC\n");
    expect(branch != std::string::npos, "ARM fp16 branch of GGML_F16_DOT_* exists");
    expect(dots != std::string::npos && branch != std::string::npos && dots < branch, "branch is inside the DOT section");
    expect(generic != std::string::npos && branch < generic, "branch precedes the generic fp16 fallback");
    if (branch != std::string::npos) {
        const auto end = source.find("#else", branch);
        const std::string block = source.substr(branch, end - branch);
        expect(block.find("GGML_F16_DOT_VEC            GGML_F32x4") != std::string::npos, "dot vector is fp32");
        expect(block.find("GGML_F16_DOT_VEC_FMA        GGML_F32x4_FMA") != std::string::npos, "fma is fp32");
        expect(block.find("GGML_F16_DOT_VEC_REDUCE     GGML_F32x4_REDUCE") != std::string::npos, "reduce is fp32");
        expect(block.find("vcvt_f32_f16(vld1_f16(") != std::string::npos, "loads widen fp16 to fp32");
        expect(block.find("GGML_F16x8") == std::string::npos && block.find("vfmaq_f16") == std::string::npos, "no fp16 accumulator");
        expect(block.find("GGML_F32_STEP") != std::string::npos && block.find("GGML_F32_EPR") != std::string::npos, "step and lane count follow fp32");
    }
    if (failures == 0) std::puts("fp16 dot patch checks passed");
    return failures == 0 ? 0 : 1;
}
