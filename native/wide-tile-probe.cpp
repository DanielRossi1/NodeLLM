// Probe for tools/check-wide-spills.sh: instantiates every wide tile as a noinline symbol with pointer-only
// arguments, so any stack access of a vector register in its disassembly is a register spill (no local arrays).
#define GGML_COMMON_IMPL_CPP
#define GGML_COMMON_DECL_CPP
#include "ggml-common.h"
#include "ggml-cpu-impl.h"
#define GGML_CPU_CLANG_WORKAROUND
#include "../../repack.h"
#include "repack-wide-tile6.h"

#define PROBE_ONE(NR, FAST)                                                                                       \
    extern "C" __attribute__((noinline)) void probe_tile_k_##NR##_##FAST(                                         \
        const ggml_wide_panel * p, const block_q8_Kx4 * a, const block_q8_Kx4 * b, const int8x16_t * sa,         \
        const int8x16_t * sb, float * s, size_t bs) {                                                             \
        wide_tile_k<NR, FAST>(*p, a, b, sa, sb, s, bs, false);                                                    \
    }
#define PROBE(NR)                                                                                                 \
    PROBE_ONE(NR, false)                                                                                          \
    PROBE_ONE(NR, true)                                                                                           \
    extern "C" __attribute__((noinline)) void probe_tile_6_##NR(const ggml_wide_panel * p, const block_q8_Kx4 * a, \
                                                                const block_q8_Kx4 * b, float * s, size_t bs) {   \
        wide_tile_6<NR>(*p, a, b, s, bs, false);                                                                  \
    }

PROBE(1)
PROBE(2)
PROBE(3)
PROBE(4)
PROBE(5)
PROBE(6)
PROBE(7)
PROBE(8)
