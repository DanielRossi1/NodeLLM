// Host test with a real GGUF (argv[1]): capping n_outputs_max at 1 (engine-memory.cpp) must leave the last-token
// logits and the greedy continuation bit-identical, while the reserved compute buffer shrinks.
#include "llama.h"
#include "llama-ext.h"
#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

namespace {
using Tokens = std::vector<llama_token>;
using ContextPtr = std::unique_ptr<llama_context, decltype(&llama_free)>;
constexpr int32_t kChunk = 256;  // engine n_batch on the host test

void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}

ContextPtr make_context(llama_model *model, uint32_t outputs_max) {
    auto params = llama_context_default_params();
    params.n_ctx = 2048; params.n_batch = kChunk; params.n_ubatch = kChunk;
    params.n_threads = params.n_threads_batch = 4;
    params.n_outputs_max = outputs_max;
    return ContextPtr(llama_init_from_model(model, params), llama_free);
}

size_t compute_bytes(const llama_context *ctx) {
    size_t total = 0;
    for (const auto &entry : llama_get_memory_breakdown(ctx)) total += entry.second.compute;
    return total;
}

struct Run { std::vector<float> logits; Tokens greedy; size_t compute = 0; };

Run run(llama_model *model, uint32_t outputs_max, const Tokens &prompt) {
    auto ctx = make_context(model, outputs_max);
    expect(ctx != nullptr, "context");
    Run result;
    result.compute = compute_bytes(ctx.get());
    for (size_t offset = 0; offset < prompt.size(); offset += kChunk) {
        const auto count = static_cast<int32_t>(std::min<size_t>(kChunk, prompt.size() - offset));
        expect(llama_decode(ctx.get(), llama_batch_get_one(const_cast<llama_token *>(prompt.data() + offset), count)) == 0,
               "prefill decode");
    }
    const int32_t vocab = llama_vocab_n_tokens(llama_model_get_vocab(model));
    const float *last = llama_get_logits_ith(ctx.get(), -1);
    result.logits.assign(last, last + vocab);
    for (int i = 0; i < 8; ++i) {
        const float *row = llama_get_logits_ith(ctx.get(), -1);
        llama_token next = static_cast<llama_token>(std::max_element(row, row + vocab) - row);
        result.greedy.push_back(next);
        expect(llama_decode(ctx.get(), llama_batch_get_one(&next, 1)) == 0, "token decode");
    }
    return result;
}
}  // namespace

int main(int argc, char **argv) {
    expect(argc >= 2, "usage: output-cap-llama model.gguf");
    llama_backend_init();
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
        llama_model_load_from_file(argv[1], llama_model_default_params()), llama_model_free);
    expect(model != nullptr, "model load");
    const auto *vocab = llama_model_get_vocab(model.get());
    std::string text;
    for (int i = 0; i < 40; ++i) text += "The output cap must not change any logit of the final token. Line " + std::to_string(i) + ".\n";
    Tokens prompt(text.size() + 8);
    const int n = llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), prompt.data(),
                                 static_cast<int32_t>(prompt.size()), true, false);
    expect(n > kChunk, "prompt spans more than one chunk");
    prompt.resize(n);

    const Run uncapped = run(model.get(), 0, prompt);
    const Run capped = run(model.get(), 1, prompt);
    expect(uncapped.logits.size() == capped.logits.size(), "same vocabulary");
    expect(std::memcmp(uncapped.logits.data(), capped.logits.data(), capped.logits.size() * sizeof(float)) == 0,
           "last-token logits bit-identical");
    expect(uncapped.greedy == capped.greedy, "greedy continuation identical");
    expect(capped.compute < uncapped.compute, "reserved compute buffer shrinks");
    std::printf("output cap: %d prompt tokens, %zu logits bit-identical, greedy x8 identical, compute %.1f -> %.1f MiB\n",
                n, capped.logits.size(), uncapped.compute / 1048576.0, capped.compute / 1048576.0);
    return 0;
}
