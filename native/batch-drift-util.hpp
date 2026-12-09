#pragma once
// Tools of the batching drift tests (batch-drift-llama-tests.cpp): a per-row tensor hash taken through cb_eval, the
// logit divergence between two rows, and the rounding of prefill chunking. Host CPU backend only.
#include <ggml-backend.h>
#include <llama.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <string>
#include <utility>
#include <vector>

/** Hashes row `row` of every plain [features, tokens] F32 tensor (one value per tensor, in graph order). Cache views and
 *  attention internals (3D, spanning other lanes' cells) are skipped: they share the dimension only by coincidence. */
struct RowHasher {
    int n_tokens = 0, row = 0;
    struct Entry { std::string name; uint64_t hash; int64_t ne0, ne2, ne3; };
    std::vector<Entry> hashes;
    static bool callback(ggml_tensor *t, bool ask, void *user) {
        auto &self = *static_cast<RowHasher *>(user);
        if (std::strstr(t->name, "cache_") != nullptr || t->type != GGML_TYPE_F32 || t->ne[1] != self.n_tokens || t->ne[2] != 1 || t->ne[3] != 1 || t->nb[0] != sizeof(float) || !t->buffer || !ggml_backend_buffer_is_host(t->buffer)) return !ask ? true : false;
        if (ask) return true;
        uint64_t hash = 1469598103934665603ull;
        for (int64_t i3 = 0; i3 < t->ne[3]; ++i3)
            for (int64_t i2 = 0; i2 < t->ne[2]; ++i2) {
                const auto *bytes = static_cast<const unsigned char *>(t->data) + i3 * t->nb[3] + i2 * t->nb[2] + self.row * t->nb[1];
                for (size_t k = 0; k < static_cast<size_t>(t->ne[0]) * sizeof(float); ++k) hash = (hash ^ bytes[k]) * 1099511628211ull;
            }
        self.hashes.push_back({ggml_get_name(t), hash, t->ne[0], t->ne[2], t->ne[3]});
        return true;
    }
};

/** KL(softmax(p) || softmax(q)) in nats over one vocabulary row, in double precision. */
inline double kl_divergence(const float *p, const float *q, int vocab) {
    const float max_p = *std::max_element(p, p + vocab), max_q = *std::max_element(q, q + vocab);
    double sum_p = 0, sum_q = 0;
    for (int i = 0; i < vocab; ++i) { sum_p += std::exp(static_cast<double>(p[i] - max_p)); sum_q += std::exp(static_cast<double>(q[i] - max_q)); }
    double kl = 0;
    for (int i = 0; i < vocab; ++i) {
        const double lp = static_cast<double>(p[i] - max_p) - std::log(sum_p), lq = static_cast<double>(q[i] - max_q) - std::log(sum_q);
        kl += std::exp(lp) * (lp - lq);
    }
    return std::max(kl, 0.0);
}

/** Final-row logits of `prompt` prefilled in a fresh single-sequence context with batches of `chunk` tokens. */
inline std::vector<float> prefill_logits(llama_model *model, const llama_context_params &params, const std::vector<llama_token> &prompt, size_t chunk) {
    std::unique_ptr<llama_context, decltype(&llama_free)> context(llama_init_from_model(model, params), llama_free);
    auto tokens = prompt;
    for (size_t offset = 0; offset < tokens.size(); offset += chunk)
        if (llama_decode(context.get(), llama_batch_get_one(tokens.data() + offset, static_cast<int32_t>(std::min(chunk, tokens.size() - offset)))))
            throw std::runtime_error("prefill probe");
    const int vocab = llama_vocab_n_tokens(llama_model_get_vocab(model));
    const float *logits = llama_get_logits_ith(context.get(), -1);
    return std::vector<float>(logits, logits + vocab);
}

inline float max_abs_difference(const std::vector<float> &a, const std::vector<float> &b) {
    float largest = 0;
    for (size_t i = 0; i < a.size() && i < b.size(); ++i) largest = std::max(largest, std::fabs(a[i] - b[i]));
    return largest;
}
