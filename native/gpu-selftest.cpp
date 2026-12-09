// On-device check of the GPU backend (docs/inference-device.md): the same short greedy run on the CPU and on the GPU, one
// model in memory at a time. Reports agreement, the largest first-step logit difference and the measured speeds as JSON.
#include "gpu-selftest.hpp"
#include "gpu-backend.hpp"
#include "kv-clear.hpp"
#include "llama.h"
#include <algorithm>
#include <chrono>
#include <cmath>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
using Clock = std::chrono::steady_clock;
constexpr int kContext = 512, kBatch = 256;
const char *kText = "The quick brown fox jumps over the lazy dog. A phone can run a small language model, "
    "but the speed depends on memory bandwidth, the number of cores and the heat the device can shed. ";

struct Side { double prefill_tps = 0, decode_tps = 0; std::vector<float> first_logits; std::vector<llama_token> tokens; std::string error; };

double seconds(Clock::time_point since) { return std::chrono::duration<double>(Clock::now() - since).count(); }

std::vector<llama_token> prompt_tokens(const llama_vocab *vocab, int count) {
    std::string text; for (int i = 0; i < 40; ++i) text += kText;
    std::vector<llama_token> tokens(text.size() + 8);
    const int n = llama_tokenize(vocab, text.data(), static_cast<int32_t>(text.size()), tokens.data(), static_cast<int32_t>(tokens.size()), true, false);
    if (n < count) throw std::runtime_error("Self-test prompt is too short");
    tokens.resize(count);
    return tokens;
}

// Prompt in ubatch chunks, then greedy decode. Returns the prompt time and appends the sampled tokens.
void run_once(llama_context *context, const llama_vocab *vocab, const std::vector<llama_token> &prompt, int decode, Side *keep) {
    clear_kv(context);
    const auto start = Clock::now();
    for (size_t at = 0; at < prompt.size(); at += kBatch) {
        auto chunk = std::vector<llama_token>(prompt.begin() + at, prompt.begin() + std::min(prompt.size(), at + kBatch));
        if (llama_decode(context, llama_batch_get_one(chunk.data(), static_cast<int32_t>(chunk.size())))) throw std::runtime_error("Prompt decode failed");
    }
    const double prompt_seconds = seconds(start);
    const int vocab_size = llama_vocab_n_tokens(vocab);
    auto start_decode = Clock::now();
    for (int i = 0; i < decode; ++i) {
        const float *logits = llama_get_logits_ith(context, -1);
        if (!logits) throw std::runtime_error("Logits unavailable");
        llama_token best = static_cast<llama_token>(std::max_element(logits, logits + vocab_size) - logits);
        if (keep && i == 0) keep->first_logits.assign(logits, logits + vocab_size);
        if (keep) keep->tokens.push_back(best);
        if (i == 0) start_decode = Clock::now(); // the first token comes from the prompt pass; time the rest
        if (llama_decode(context, llama_batch_get_one(&best, 1))) throw std::runtime_error("Token decode failed");
    }
    if (keep) { keep->prefill_tps = prompt.size() / prompt_seconds; keep->decode_tps = decode / seconds(start_decode); }
}

Side measure(const std::string &path, bool gpu, int threads, int prompt_count, int decode) {
    Side side;
    try {
        auto params = llama_model_default_params();
        params.devices = model_devices(gpu);
        params.n_gpu_layers = gpu ? -1 : 0;
        params.use_extra_bufts = !gpu;
        if (gpu && !params.devices[0]) throw std::runtime_error("GPU device not loaded");
        std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(path.c_str(), params), llama_model_free);
        if (!model) throw std::runtime_error("Model did not load");
        auto cp = llama_context_default_params();
        cp.n_ctx = kContext; cp.n_batch = kBatch; cp.n_ubatch = kBatch; cp.n_threads = cp.n_threads_batch = threads;
        cp.swa_full = false; cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_DISABLED;
        std::unique_ptr<llama_context, decltype(&llama_free)> context(llama_init_from_model(model.get(), cp), llama_free);
        if (!context) throw std::runtime_error("Context did not allocate");
        const auto *vocab = llama_model_get_vocab(model.get());
        const auto prompt = prompt_tokens(vocab, prompt_count);
        run_once(context.get(), vocab, prompt, 2, nullptr); // warm-up: kernel compile and first-touch costs stay out of the timing
        run_once(context.get(), vocab, prompt, decode, &side);
    } catch (const std::exception &error) { side.error = error.what(); }
    return side;
}

std::string json(const Side &side) {
    std::string error; for (char c : side.error) error += (c == '"' || c == '\\' || static_cast<unsigned char>(c) < 0x20) ? ' ' : c;
    return "{\"prefillTps\":" + std::to_string(side.prefill_tps) + ",\"decodeTps\":" + std::to_string(side.decode_tps) +
           ",\"error\":" + (error.empty() ? "null" : "\"" + error + "\"") + "}";
}
}

std::string run_gpu_self_test(const std::string &file, int threads, int prompt_count, int decode_count) {
    if (threads < 1 || threads > 32 || prompt_count < 32 || prompt_count > kContext - 128 || decode_count < 4 || decode_count > 96) throw std::runtime_error("Invalid self-test size");
    const Side cpu = measure(file, false, threads, prompt_count, decode_count);
    const Side gpu = cpu.error.empty() ? measure(file, true, threads, prompt_count, decode_count) : Side{};
    double max_diff = 0; int common = 0; bool top = false;
    if (cpu.error.empty() && gpu.error.empty()) {
        for (size_t i = 0; i < cpu.first_logits.size(); ++i) max_diff = std::max(max_diff, static_cast<double>(std::fabs(cpu.first_logits[i] - gpu.first_logits[i])));
        top = !cpu.tokens.empty() && cpu.tokens[0] == gpu.tokens[0];
        while (common < decode_count && cpu.tokens[common] == gpu.tokens[common]) ++common;
    }
    return "{\"cpu\":" + json(cpu) + ",\"gpu\":" + json(gpu) + ",\"firstTopMatch\":" + (top ? "true" : "false") +
        ",\"maxLogitDiff\":" + std::to_string(max_diff) + ",\"agreeingTokens\":" + std::to_string(common) +
        ",\"decodeTokens\":" + std::to_string(decode_count) + ",\"promptTokens\":" + std::to_string(prompt_count) + "}";
}
