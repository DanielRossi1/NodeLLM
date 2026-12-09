// With a real GGUF (argv[1]): prompt chunks decoded with sparse logits (prompt-batch.hpp) leave the context and the final
// logits bit-identical to llama_batch_get_one chunks, and a chunk without any output is accepted by llama_decode.
#include "prompt-batch.hpp"
#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

namespace {
void expect(bool ok, const char *what) { if (!ok) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); } }
using Context = std::unique_ptr<llama_context, decltype(&llama_free)>;

Context make(llama_model *model) {
    auto params = llama_context_default_params();
    params.n_ctx = 2048; params.n_batch = 256; params.n_ubatch = 64;
    return Context(llama_init_from_model(model, params), llama_free);
}
}  // namespace

int main(int argc, char **argv) {
    expect(argc >= 2, "usage: prompt-batch-llama model.gguf");
    llama_backend_init();
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(argv[1], llama_model_default_params()), llama_model_free);
    expect(model != nullptr, "model load");
    std::string text;
    for (int i = 0; i < 40; ++i) text += "Riga " + std::to_string(i) + ": il nodo accetta la richiesta in coda e risponde. ";
    std::vector<llama_token> tokens(text.size() + 8);
    tokens.resize(static_cast<size_t>(llama_tokenize(llama_model_get_vocab(model.get()), text.c_str(), static_cast<int32_t>(text.size()),
                                                     tokens.data(), static_cast<int32_t>(tokens.size()), true, true)));
    expect(tokens.size() > 600, "prompt long enough for three chunks");
    const size_t chunk = 256;
    auto reference = make(model.get()), sparse = make(model.get());
    expect(reference && sparse, "contexts");
    for (size_t at = 0; at < tokens.size(); at += chunk) {
        const int32_t n = static_cast<int32_t>(std::min(chunk, tokens.size() - at));
        expect(llama_decode(reference.get(), llama_batch_get_one(tokens.data() + at, n)) == 0, "reference chunk");
    }
    PromptBatch batches;
    for (size_t at = 0; at < tokens.size(); at += chunk) {
        const size_t n = std::min(chunk, tokens.size() - at);
        expect(llama_decode(sparse.get(), batches.view(tokens.data() + at, n, at + n == tokens.size())) == 0, "sparse chunk");
    }
    const int vocab = llama_vocab_n_tokens(llama_model_get_vocab(model.get()));
    const float *a = llama_get_logits_ith(reference.get(), -1), *b = llama_get_logits_ith(sparse.get(), -1);
    expect(a && b && std::memcmp(a, b, sizeof(float) * static_cast<size_t>(vocab)) == 0, "final logits are bit-identical");
    expect(llama_memory_seq_pos_max(llama_get_memory(sparse.get()), 0) == static_cast<llama_pos>(tokens.size()) - 1, "positions advanced implicitly");
    // A warm-up pass has no output at all, and decoding continues correctly afterwards.
    auto warm = make(model.get());
    for (size_t at = 0; at < tokens.size(); at += chunk)
        expect(llama_decode(warm.get(), batches.view(tokens.data() + at, std::min(chunk, tokens.size() - at), false)) == 0, "chunk without outputs");
    llama_token last = tokens.back();
    expect(llama_decode(warm.get(), batches.view(&last, 1, true)) == 0 && llama_get_logits_ith(warm.get(), -1) != nullptr, "decode after a no-output pass");
    std::puts("prompt batch checks passed: sparse-logit chunks bit-identical to llama_batch_get_one");
}
