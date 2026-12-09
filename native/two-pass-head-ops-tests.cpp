// Host test for the robustness of the two-pass head ops (native/patches/two-pass-head): selection is a strict total order
// even with NaN/Inf logits (ties by id), and the finalize node clamps coarse overshoots, scores non-finite coarse values
// exactly and gives every thread split the same result. Links libllama built from the patched tree (needs src/ headers).
#include "llama-two-pass-head-impl.h"
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <vector>

static void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}

static ggml_context *make_context() { return ggml_init({ 8u << 20, nullptr, false }); }

// Reference order of select: finite by descending value, then everything else; ties and non-finite by ascending id.
static std::vector<int32_t> reference_top(const std::vector<float> &l, int n) {
    std::vector<int32_t> ids(l.size());
    for (size_t i = 0; i < ids.size(); ++i) ids[i] = static_cast<int32_t>(i);
    std::stable_sort(ids.begin(), ids.end(), [&](int32_t a, int32_t b) {
        const bool fa = std::isfinite(l[a]), fb = std::isfinite(l[b]);
        return fa != fb ? fa : (fa && l[a] != l[b] ? l[a] > l[b] : false);
    });
    ids.resize(n);
    return ids;
}

static std::vector<int32_t> select_top(const std::vector<float> &logits, int n_cand) {
    ggml_context *ctx = make_context();
    ggml_tensor *coarse = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, static_cast<int64_t>(logits.size()), 1);
    std::copy(logits.begin(), logits.end(), static_cast<float *>(coarse->data));
    ggml_tensor *dst = ggml_new_tensor_2d(ctx, GGML_TYPE_I32, n_cand, 1);
    dst->src[0] = coarse;
    llama_two_pass_head_select(dst, 0, 1, nullptr);
    std::vector<int32_t> picked(static_cast<int32_t *>(dst->data), static_cast<int32_t *>(dst->data) + n_cand);
    ggml_free(ctx);
    return picked;
}

static void check_selection() {
    const float nan = std::nanf(""), inf = INFINITY;
    std::vector<float> l(40000);
    for (size_t i = 0; i < l.size(); ++i) l[i] = static_cast<float>((i * 2654435761u) % 1000) / 100.0f;  // many ties
    for (size_t i = 0; i < l.size(); i += 97) l[i] = nan;
    for (size_t i = 5; i < l.size(); i += 331) l[i] = (i & 1) ? inf : -inf;
    auto picked = select_top(l, 300);
    auto want = reference_top(l, 300);
    std::sort(picked.begin(), picked.end()); std::sort(want.begin(), want.end());
    expect(picked == want, "selection equals the total-order reference with NaN, Inf and ties");
    expect(std::adjacent_find(picked.begin(), picked.end()) == picked.end(), "selected ids are distinct");
    std::vector<float> all_nan(5000, nan);
    auto first = select_top(all_nan, 16);
    std::sort(first.begin(), first.end());
    expect(first == reference_top(all_nan, 16) && first[0] == 0 && first[15] == 15, "an all-NaN column picks the lowest ids");
    expect(select_top(l, 300) == select_top(l, 300), "selection is deterministic");
}

static std::vector<float> run_finalize(llama_two_pass_head &st, const std::vector<float> &refined, const std::vector<int32_t> &cand,
                                       const std::vector<float> &hidden, int threads) {
    ggml_context *ctx = make_context();
    const int64_t n_vocab = static_cast<int64_t>(refined.size());
    ggml_tensor *dst = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, n_vocab, 1);
    std::copy(refined.begin(), refined.end(), static_cast<float *>(dst->data));
    ggml_tensor *sel = ggml_new_tensor_2d(ctx, GGML_TYPE_I32, static_cast<int64_t>(cand.size()), 1);
    std::copy(cand.begin(), cand.end(), static_cast<int32_t *>(sel->data));
    ggml_tensor *hid = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, static_cast<int64_t>(hidden.size()), 1);
    std::copy(hidden.begin(), hidden.end(), static_cast<float *>(hid->data));
    dst->src[1] = sel; dst->src[2] = hid;
    for (int t = 0; t < threads; ++t) llama_two_pass_head_finalize(dst, t, threads, &st);
    std::vector<float> out(static_cast<float *>(dst->data), static_cast<float *>(dst->data) + n_vocab);
    ggml_free(ctx);
    return out;
}

static void check_finalize() {
    const int n_embd = 8, n_vocab = 64;
    ggml_context *ctx = make_context();
    llama_two_pass_head st;
    st.exact = ggml_new_tensor_2d(ctx, GGML_TYPE_F16, n_embd, n_vocab);
    std::vector<float> hidden(n_embd);
    for (int k = 0; k < n_embd; ++k) hidden[k] = 0.25f * static_cast<float>(k + 1);
    for (int r = 0; r < n_vocab; ++r)
        for (int k = 0; k < n_embd; ++k) static_cast<ggml_fp16_t *>(st.exact->data)[r * n_embd + k] = ggml_fp32_to_fp16(0.125f * static_cast<float>((r + k) % 5));
    std::vector<float> exact(n_vocab);
    for (int r = 0; r < n_vocab; ++r) { float sum = 0; for (int k = 0; k < n_embd; ++k) sum += 0.125f * static_cast<float>((r + k) % 5) * hidden[k]; exact[r] = sum; }
    std::vector<float> refined(n_vocab, -3.0f);
    const std::vector<int32_t> cand = {3, 10, 20};
    refined[3] = 5.0f; refined[10] = 2.0f; refined[20] = -1.0f;
    refined[7] = 40.0f;                    // coarse overshoot far above every refined logit: clamped
    refined[8] = 4.9f;                     // below the best refined logit: untouched
    refined[9] = std::nanf("");            // non-finite coarse value: scored exactly
    refined[11] = INFINITY;
    const auto out = run_finalize(st, refined, cand, hidden, 1);
    expect(out[3] == 5.0f && out[10] == 2.0f && out[20] == -1.0f, "candidate values are never written");
    expect(out[7] == std::nextafter(5.0f, -INFINITY) && out[7] < out[3], "an overshoot lands just under the best refined logit");
    expect(out[8] == 4.9f && out[0] == -3.0f, "values below the bound are kept");
    expect(std::fabs(out[9] - exact[9]) < 1e-3f && std::fabs(out[11] - exact[11]) < 1e-3f, "non-finite coarse values are scored exactly");
    for (int v = 0; v < n_vocab; ++v) expect(std::isfinite(out[v]), "every logit stays finite");
    for (int threads : {2, 3, 8}) expect(run_finalize(st, refined, cand, hidden, threads) == out, "thread splits give the same logits");
    std::vector<float> none_finite = refined;
    for (int c : cand) none_finite[c] = std::nanf("");
    const auto fallback = run_finalize(st, none_finite, cand, hidden, 4);
    expect(std::fabs(fallback[0] - exact[0]) < 1e-3f && std::fabs(fallback[63] - exact[63]) < 1e-3f, "no finite candidate: exact scoring");
    ggml_free(ctx);
}

int main() {
    check_selection();
    check_finalize();
    std::puts("two-pass head ops tests passed: total-order selection, clamp, exact fallback, thread-split invariance");
    return 0;
}
