// Host test with a real tied-embedding GGUF (argv[1]): the two-pass output layer (native/patches/two-pass-head)
// must change the logits (so it is active) while staying close to the exact head: mean KL below 1e-2 and the same
// top token at 97% of the positions or more (the misses are near-ties of the exact head).
#include "llama.h"
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>

namespace {
using Tokens = std::vector<llama_token>;

void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}

std::vector<float> all_logits(const char *path, const Tokens &tokens, int &n_vocab) {
    llama_model *model = llama_model_load_from_file(path, llama_model_default_params());
    expect(model != nullptr, "model load");
    auto params = llama_context_default_params();
    params.n_ctx = params.n_batch = params.n_ubatch = static_cast<uint32_t>(tokens.size() + 8);
    llama_context *ctx = llama_init_from_model(model, params);
    expect(ctx != nullptr, "context");
    llama_batch batch = llama_batch_init(static_cast<int32_t>(tokens.size()), 0, 1);
    for (size_t i = 0; i < tokens.size(); ++i) {
        batch.token[i] = tokens[i]; batch.pos[i] = static_cast<llama_pos>(i);
        batch.n_seq_id[i] = 1; batch.seq_id[i][0] = 0; batch.logits[i] = 1;
    }
    batch.n_tokens = static_cast<int32_t>(tokens.size());
    expect(llama_decode(ctx, batch) == 0, "decode");
    n_vocab = llama_vocab_n_tokens(llama_model_get_vocab(model));
    std::vector<float> out(static_cast<size_t>(n_vocab) * tokens.size());
    for (size_t i = 0; i < tokens.size(); ++i) {
        const float *row = llama_get_logits_ith(ctx, static_cast<int32_t>(i));
        std::copy(row, row + n_vocab, out.begin() + static_cast<long>(i) * n_vocab);
    }
    llama_batch_free(batch); llama_free(ctx); llama_model_free(model);
    return out;
}

// KL(p || q) of two logit rows and whether their argmax agrees.
double kl_row(const float *p, const float *q, int n, bool &same_top) {
    const float mp = *std::max_element(p, p + n), mq = *std::max_element(q, q + n);
    double zp = 0, zq = 0;
    for (int v = 0; v < n; ++v) { zp += std::exp(p[v] - mp); zq += std::exp(q[v] - mq); }
    double kl = 0;
    for (int v = 0; v < n; ++v) {
        const double lp = p[v] - mp - std::log(zp), lq = q[v] - mq - std::log(zq);
        kl += std::exp(lp) * (lp - lq);
    }
    same_top = std::max_element(p, p + n) - p == std::max_element(q, q + n) - q;
    return kl;
}
}  // namespace

int main(int argc, char **argv) {
    expect(argc >= 2, "usage: two-pass-head-llama model.gguf");
    llama_backend_init();
    std::string text;
    for (int i = 0; i < 12; ++i)
        text += "Il nodo locale risponde alle richieste in coda; the scheduler keeps the master first. Riga " + std::to_string(i) + ".\n";
    auto vocab_params = llama_model_default_params();
    vocab_params.vocab_only = true;
    llama_model *vocab_model = llama_model_load_from_file(argv[1], vocab_params);
    expect(vocab_model != nullptr, "vocab load");
    Tokens tokens(text.size() + 8);
    tokens.resize(static_cast<size_t>(llama_tokenize(llama_model_get_vocab(vocab_model), text.c_str(), static_cast<int32_t>(text.size()),
                                                     tokens.data(), static_cast<int32_t>(tokens.size()), true, false)));
    llama_model_free(vocab_model);

    int n_vocab = 0;
    unsetenv("LLAMA_TWO_PASS_HEAD");
    const auto exact = all_logits(argv[1], tokens, n_vocab);
    setenv("LLAMA_TWO_PASS_HEAD", "q2_K", 1);
    setenv("LLAMA_TWO_PASS_MAX_ROWS", "4096", 1);  // one batch covers every position: force the coarse head
    const auto two_pass = all_logits(argv[1], tokens, n_vocab);
    unsetenv("LLAMA_TWO_PASS_HEAD");
    unsetenv("LLAMA_TWO_PASS_MAX_ROWS");
    expect(exact != two_pass, "two-pass head active (logits differ)");
    double kl_sum = 0, kl_max = 0;
    size_t same = 0;
    for (size_t i = 0; i < tokens.size(); ++i) {
        bool same_top = false;
        const double kl = kl_row(&exact[i * n_vocab], &two_pass[i * n_vocab], n_vocab, same_top);
        kl_sum += kl; kl_max = std::max(kl_max, kl); same += same_top;
    }
    const double kl_mean = kl_sum / tokens.size(), agreement = static_cast<double>(same) / tokens.size();
    std::printf("two-pass head q2_K: %zu positions, KL mean %.2e max %.2e, top-1 agreement %.4f\n", tokens.size(), kl_mean, kl_max, agreement);
    expect(kl_mean < 1e-2, "mean KL below 1e-2");
    expect(agreement >= 0.97, "top-1 agreement at least 97%");
    return 0;
}
