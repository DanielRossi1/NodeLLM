// Quality measurement of quantized KV formats against the F16 reference (host, patched llama build). Not a pass/fail speed test:
// it prints, per format, the mean and max KL(reference || format) of the next-token distribution and the greedy agreement.
// Teacher forcing: every format is fed the reference greedy tokens, so one early disagreement does not compound.
// Usage: kv-quality-llama-tests <model.gguf> [context=1024] [steps=32]. A format the runtime refuses is reported as such.
#include "llama.h"
#include "prefix-snapshot-llama-test-util.hpp"
#include <cstdlib>
#include <string>

struct Format { const char *name; ggml_type key; ggml_type value; bool flash; };

static std::vector<llama_token> prompt_tokens(const llama_vocab *vocab) {
    std::string text;
    for (int i = 0; i < 40; ++i) text += "Quantized caches trade a little precision for memory; line " + std::to_string(i) + " of the test. ";
    std::vector<llama_token> tokens(text.size() + 8);
    const int n = llama_tokenize(vocab, text.c_str(), (int32_t) text.size(), tokens.data(), (int32_t) tokens.size(), true, true);
    expect(n > 0, "tokenize");
    tokens.resize((size_t) n);
    return tokens;
}

static ContextPtr make(llama_model *model, uint32_t n_ctx, const Format &format) {
    auto cp = llama_context_default_params();
    cp.n_ctx = n_ctx; cp.n_batch = 128; cp.n_ubatch = 128; cp.n_threads = 4; cp.n_threads_batch = 4;
    cp.type_k = format.key; cp.type_v = format.value;
    cp.flash_attn_type = format.flash ? LLAMA_FLASH_ATTN_TYPE_ENABLED : LLAMA_FLASH_ATTN_TYPE_DISABLED;
    return ContextPtr(llama_init_from_model(model, cp), llama_free);
}

static std::vector<float> softmax(const std::vector<float> &logits) {
    const float top = *std::max_element(logits.begin(), logits.end());
    std::vector<float> p(logits.size());
    double sum = 0;
    for (size_t i = 0; i < logits.size(); ++i) { p[i] = std::exp(logits[i] - top); sum += p[i]; }
    for (float &value : p) value = static_cast<float>(value / sum);
    return p;
}

static double kl(const std::vector<float> &p, const std::vector<float> &q) {
    double total = 0;
    for (size_t i = 0; i < p.size(); ++i) if (p[i] > 0) total += p[i] * (std::log(p[i]) - std::log(std::max(q[i], 1e-30f)));
    return total;
}

// Prompt in batches of n_batch (the context is created with 128), like the app does.
static void decode_prompt(llama_context *context, const std::vector<llama_token> &tokens, const char *what) {
    for (size_t at = 0; at < tokens.size(); at += 128) {
        const size_t count = std::min<size_t>(128, tokens.size() - at);
        expect(llama_decode(context, llama_batch_get_one(const_cast<llama_token *>(tokens.data() + at), (int32_t) count)) == 0, what);
    }
}

static llama_token argmax(const std::vector<float> &logits) {
    return (llama_token) (std::max_element(logits.begin(), logits.end()) - logits.begin());
}

int main(int argc, char **argv) {
    expect(argc > 1, "usage: kv-quality-llama-tests <model.gguf> [context] [steps]");
    const uint32_t n_ctx = argc > 2 ? (uint32_t) std::atoi(argv[2]) : 1024;
    const int steps = argc > 3 ? std::atoi(argv[3]) : 32;
    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    ModelPtr model(llama_model_load_from_file(argv[1], mp), llama_model_free);
    expect(model != nullptr, "model loads");
    const auto *vocab = llama_model_get_vocab(model.get());
    const int32_t n_vocab = llama_vocab_n_tokens(vocab);
    const auto prompt = prompt_tokens(vocab);
    llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);

    // Reference: F16 (flash off). Greedy continuation recorded once, then replayed through every format.
    const Format reference{"F16", GGML_TYPE_F16, GGML_TYPE_F16, false};
    const Format formats[] = {{"K8/V16", GGML_TYPE_Q8_0, GGML_TYPE_F16, false}, {"K8/V8", GGML_TYPE_Q8_0, GGML_TYPE_Q8_0, true},
                              {"K8/V4", GGML_TYPE_Q8_0, GGML_TYPE_Q4_0, true}, {"K4/V4", GGML_TYPE_Q4_0, GGML_TYPE_Q4_0, true}};
    auto ref = make(model.get(), n_ctx, reference);
    expect(ref != nullptr, "reference context");
    std::vector<llama_token> tokens = prompt;
    decode_prompt(ref.get(), tokens, "reference prompt");
    std::vector<std::vector<float>> ref_probs;
    std::vector<llama_token> continuation;
    for (int s = 0; s <= steps; ++s) {
        const auto logits = logits_of(ref.get(), n_vocab);
        ref_probs.push_back(softmax(logits));
        if (s == steps) break;
        const llama_token next = argmax(logits);
        continuation.push_back(next);
        expect(llama_decode(ref.get(), llama_batch_get_one(const_cast<llama_token *>(&next), 1)) == 0, "reference step");
    }
    std::printf("reference F16 ctx %u, prompt %zu tokens, %d greedy steps\n", n_ctx, prompt.size(), steps);

    for (const Format &format : formats) {
        auto context = make(model.get(), n_ctx, format);
        if (!context) { std::printf("%-7s context refused by the runtime\n", format.name); continue; }
        decode_prompt(context.get(), tokens, "format prompt");
        double sum = 0, worst = 0; int agree = 0;
        for (int s = 0; s <= steps; ++s) {
            const auto logits = logits_of(context.get(), n_vocab);
            const auto q = softmax(logits);
            const double divergence = kl(ref_probs[(size_t) s], q);
            sum += divergence; worst = std::max(worst, divergence);
            agree += argmax(logits) == argmax(ref_probs[(size_t) s]) ? 1 : 0;
            if (s == steps) break;
            const llama_token next = continuation[(size_t) s];
            expect(llama_decode(context.get(), llama_batch_get_one(const_cast<llama_token *>(&next), 1)) == 0, "format step");
        }
        std::printf("%-7s flash=%d mean KL %.6f max KL %.6f top-1 agreement %d/%d\n", format.name, format.flash ? 1 : 0, sum / (steps + 1),
                    worst, agree, steps + 1);
    }
    return 0;
}
