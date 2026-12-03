// Host op test for GGML_OP_GATED_DELTA_NET_INPLACE (native/patches/recurrent-inplace): on the CPU backend it must
// produce exactly the attention scores and final state of ggml_gated_delta_net (K == 1, and slot 0 of K == 4),
// bit for bit, while writing the state into its input. Covers scalar/KDA gates, H_k < H_v, several sequences,
// one and several tokens, a state that is a row view of a larger cache tensor, and 1/4 threads.
#include "ggml.h"
#include "ggml-cpu.h"
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <random>
#include <vector>

namespace {
void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}

void fill(ggml_tensor *t, std::mt19937 &rng, float lo, float hi) {
    std::uniform_real_distribution<float> dist(lo, hi);
    auto *data = static_cast<float *>(t->data);
    for (int64_t i = 0; i < ggml_nelements(t); ++i) data[i] = dist(rng);
}

struct Case { int64_t S, H_k, H_v, T, B, K; bool kda; int threads; };

void run(const Case &c, unsigned seed) {
    ggml_init_params ip{128ull << 20, nullptr, false};
    ggml_context *ctx = ggml_init(ip);
    std::mt19937 rng(seed);
    ggml_tensor *q = ggml_new_tensor_4d(ctx, GGML_TYPE_F32, c.S, c.H_k, c.T, c.B);
    ggml_tensor *k = ggml_new_tensor_4d(ctx, GGML_TYPE_F32, c.S, c.H_k, c.T, c.B);
    ggml_tensor *v = ggml_new_tensor_4d(ctx, GGML_TYPE_F32, c.S, c.H_v, c.T, c.B);
    ggml_tensor *g = ggml_new_tensor_4d(ctx, GGML_TYPE_F32, c.kda ? c.S : 1, c.H_v, c.T, c.B);
    ggml_tensor *beta = ggml_new_tensor_4d(ctx, GGML_TYPE_F32, 1, c.H_v, c.T, c.B);
    const int64_t row = c.S * c.S * c.H_v, head = 2;  // cache rows: the ubatch states start at row `head`
    ggml_tensor *cache = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, row, c.B + 4);
    fill(q, rng, -1, 1); fill(k, rng, -0.3f, 0.3f); fill(v, rng, -1, 1);
    fill(g, rng, -0.5f, 0); fill(beta, rng, 0, 1); fill(cache, rng, -0.2f, 0.2f);
    std::vector<float> before(static_cast<const float *>(cache->data),
                              static_cast<const float *>(cache->data) + ggml_nelements(cache));

    ggml_tensor *rows = ggml_view_2d(ctx, cache, row, c.B, cache->nb[1], head * cache->nb[1]);
    ggml_tensor *s_ref = ggml_reshape_4d(ctx, ggml_cont(ctx, rows), c.S, c.S, c.H_v, c.B);
    ggml_tensor *ref = ggml_gated_delta_net(ctx, q, k, v, g, beta, s_ref, c.K);
    ggml_cgraph *gf_ref = ggml_new_graph(ctx);
    ggml_build_forward_expand(gf_ref, ref);
    expect(ggml_graph_compute_with_ctx(ctx, gf_ref, c.threads) == GGML_STATUS_SUCCESS, "reference compute");

    ggml_tensor *s_in = ggml_reshape_4d(ctx, rows, c.S, c.S, c.H_v, c.B);
    ggml_tensor *out = ggml_gated_delta_net_inplace(ctx, q, k, v, g, beta, s_in);
    expect(ggml_nelements(out) == c.S * c.H_v * c.T * c.B, "scores only");
    ggml_cgraph *gf = ggml_new_graph(ctx);
    ggml_build_forward_expand(gf, out);
    expect(ggml_graph_compute_with_ctx(ctx, gf, c.threads) == GGML_STATUS_SUCCESS, "in-place compute");

    const auto *ref_data = static_cast<const float *>(ref->data);
    const size_t scores = static_cast<size_t>(ggml_nelements(out));
    expect(std::memcmp(out->data, ref_data, scores * sizeof(float)) == 0, "scores bit-identical");
    const auto *cache_data = static_cast<const float *>(cache->data);
    // slot 0 (final state) follows the scores in the reference output
    expect(std::memcmp(cache_data + head * row, ref_data + scores, static_cast<size_t>(row * c.B) * sizeof(float)) == 0,
           "state written in place bit-identical");
    for (int64_t r = 0; r < c.B + 4; ++r) {
        if (r >= head && r < head + c.B) continue;
        expect(std::memcmp(cache_data + r * row, before.data() + r * row, static_cast<size_t>(row) * sizeof(float)) == 0,
               "rows outside the ubatch untouched");
    }
    ggml_free(ctx);
}
}  // namespace

int main() {
    const Case cases[] = {
        {128, 16, 16, 1, 1, 1, false, 4}, {128, 16, 16, 1, 4, 1, false, 4}, {128, 16, 16, 1, 3, 4, false, 4},
        {64, 2, 8, 1, 5, 1, false, 1},    {64, 2, 8, 1, 2, 4, true, 4},     {32, 4, 4, 3, 2, 1, false, 4},
        {32, 4, 4, 2, 3, 1, true, 1},
    };
    unsigned seed = 1;
    for (const Case &c : cases) run(c, seed++);
    std::printf("gated delta net in-place: %zu cases bit-identical\n", sizeof(cases) / sizeof(cases[0]));
    return 0;
}
