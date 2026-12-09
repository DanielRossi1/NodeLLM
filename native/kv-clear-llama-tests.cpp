// Host test with a real attention-only GGUF (argv[1]): clean resets skip zeroing (kv-clear.hpp) and a context reused after
// such a reset gives logits bit-identical to a fresh context; failures, missing models and recurrent models zero.
#include "kv-clear.hpp"
#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <vector>

static void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}

static std::vector<float> last_logits(llama_context *context, std::vector<llama_token> tokens, int n_vocab) {
    expect(llama_decode(context, llama_batch_get_one(tokens.data(), static_cast<int32_t>(tokens.size()))) == 0, "decode");
    const float *row = llama_get_logits_ith(context, -1);
    return std::vector<float>(row, row + n_vocab);
}

int main(int argc, char **argv) {
    expect(argc >= 2, "usage: kv-clear-llama model.gguf");
    llama_backend_init();
    llama_model *model = llama_model_load_from_file(argv[1], llama_model_default_params());
    expect(model != nullptr, "model load");
    expect(!llama_model_is_recurrent(model) && !llama_model_is_hybrid(model), "the fixture is attention-only");
    expect(!kv_clear_zeroes(model, false), "a clean reset of an attention-only model skips zeroing");
    expect(kv_clear_zeroes(model, true), "after a failure the buffers are zeroed");
    expect(kv_clear_zeroes(nullptr, false), "an unknown model is zeroed");
    auto params = llama_context_default_params();
    params.n_ctx = 256; params.n_batch = params.n_ubatch = 64; params.n_threads = params.n_threads_batch = 2;
    const int n_vocab = llama_vocab_n_tokens(llama_model_get_vocab(model));
    const std::vector<llama_token> first = {1, 50, 60, 70, 80, 90, 100, 110, 120}, second = {7, 20, 33, 45, 58};
    llama_context *fresh = llama_init_from_model(model, params), *reused = llama_init_from_model(model, params);
    const auto want = last_logits(fresh, second, n_vocab);
    last_logits(reused, first, n_vocab);
    clear_kv(reused);                                    // data = false: stale cells of `first` stay in the buffers
    const auto got = last_logits(reused, second, n_vocab);
    expect(std::memcmp(want.data(), got.data(), want.size() * sizeof(float)) == 0, "reuse after a clean reset is bit-identical to a fresh context");
    clear_kv(reused, true);
    expect(std::memcmp(want.data(), last_logits(reused, second, n_vocab).data(), want.size() * sizeof(float)) == 0, "zeroing reset is bit-identical too");
    llama_free(fresh); llama_free(reused); llama_model_free(model);
    std::puts("kv clear tests passed: policy and bit-exact reuse after a data=false reset");
    return 0;
}
