// Host test with a real GGUF (argv[1]): the step checkpoint of prompt P, restored after an answer was decoded, must give the
// same logits and greedy tokens as a cold prefill of P+S. Prints reuse, timings and error figures for the report.
#include "llama.h"
#include "prefix-snapshot-llama.hpp"
#include "prefix-restore.hpp"
#include "step-checkpoint.hpp"
#include <chrono>
#include <cmath>
#include <cstdio>
#include <algorithm>
#include <cstdlib>
#include <memory>
#include <string>
#include <vector>

namespace {
using Clock = std::chrono::steady_clock;
using Tokens = std::vector<llama_token>;
using ContextPtr = std::unique_ptr<llama_context, decltype(&llama_free)>;
constexpr int32_t kChunk = 256; // engine n_batch on the host test

void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}
double ms_since(Clock::time_point start) { return std::chrono::duration<double, std::milli>(Clock::now() - start).count(); }

// Prefill in engine-sized chunks, as generation.cpp does; returns the wall time in ms.
double prefill(llama_context *ctx, const Tokens &tokens, size_t from, size_t to) {
    const auto start = Clock::now();
    for (size_t offset = from; offset < to; offset += kChunk) {
        const size_t count = std::min<size_t>(kChunk, to - offset);
        expect(llama_decode(ctx, llama_batch_get_one(const_cast<llama_token *>(tokens.data() + offset), static_cast<int32_t>(count))) == 0, "prefill decode");
    }
    return ms_since(start);
}

llama_token argmax(const float *logits, int32_t vocab) {
    return static_cast<llama_token>(std::max_element(logits, logits + vocab) - logits);
}

// Greedy continuation of [count] tokens from the logits of the last decoded token.
Tokens greedy(llama_context *ctx, int32_t vocab, int count) {
    Tokens out;
    for (int i = 0; i < count; ++i) {
        const llama_token next = argmax(llama_get_logits_ith(ctx, -1), vocab);
        out.push_back(next);
        expect(llama_decode(ctx, llama_batch_get_one(const_cast<llama_token *>(&out.back()), 1)) == 0, "greedy decode");
    }
    return out;
}

std::vector<float> logits_of(llama_context *ctx, int32_t vocab) {
    const float *values = llama_get_logits_ith(ctx, -1);
    return std::vector<float>(values, values + vocab);
}

ContextPtr make(llama_model *model) {
    auto params = llama_context_default_params();
    params.n_ctx = 2048; params.n_batch = kChunk; params.n_ubatch = kChunk; params.n_threads = 4; params.n_threads_batch = 4;
    return ContextPtr(llama_init_from_model(model, params), llama_free);
}
} // namespace

int main(int argc, char **argv) {
    expect(argc > 1, "usage: step-checkpoint-llama <model.gguf>");
    llama_backend_init();
    auto model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(argv[1], model_params), llama_model_free);
    expect(model != nullptr, "model loads");
    const auto *vocab_ptr = llama_model_get_vocab(model.get());
    const int32_t vocab = llama_vocab_n_tokens(vocab_ptr);

    auto tokenize = [&](const std::string &text) {
        Tokens out(text.size() + 16);
        const int32_t count = llama_tokenize(vocab_ptr, text.c_str(), static_cast<int32_t>(text.size()), out.data(),
                                             static_cast<int32_t>(out.size()), true, false);
        expect(count > 0, "tokenize");
        out.resize(static_cast<size_t>(count));
        return out;
    };
    std::string system_text;
    for (int i = 0; i < 40; ++i) system_text += "Sei un assistente che risponde in italiano, con accenti corretti e concisione. ";
    const Tokens prompt = tokenize(system_text + "Leggi il file di progetto e riassumilo.");
    const Tokens suffix = tokenize(" Risultato del tool: lettura completata, 12 righe. Continua.");
    Tokens full = prompt; full.insert(full.end(), suffix.begin(), suffix.end());
    std::printf("prompt P=%zu tokens, suffix S=%zu tokens\n", prompt.size(), suffix.size());

    // Cold reference: the whole P+S prefilled from an empty context, then 8 greedy tokens.
    auto cold = make(model.get());
    const double cold_ms = prefill(cold.get(), full, 0, full.size());
    const auto cold_logits = logits_of(cold.get(), vocab);
    const Tokens cold_greedy = greedy(cold.get(), vocab, 8);

    // Step 1: prefill up to the turn boundary B (the last 4 tokens stand for the generation prompt), keep the checkpoint,
    // then prefill the rest of P and decode a 40-token answer that is not part of step 2.
    const size_t boundary = prompt.size() - 4;
    auto live = make(model.get());
    const double step1_ms = prefill(live.get(), prompt, 0, boundary);
    const auto state = capture_sequence(live.get());
    expect(!state.empty(), "checkpoint state captures");
    const StepCheckpoint checkpoint{"owner|bench", std::vector<int32_t>(prompt.begin(), prompt.begin() + static_cast<std::ptrdiff_t>(boundary)), state};
    prefill(live.get(), prompt, boundary, prompt.size());
    greedy(live.get(), vocab, 40);

    // Step 2: the checkpoint must be reused for exactly B tokens; the rest of P+S is prefilled.
    const size_t reuse = checkpoint_reuse(checkpoint, "owner|bench", full);
    expect(reuse == boundary, "checkpoint reuses the tokens before the turn boundary");
    const auto restore_start = Clock::now();
    expect(restore_sequence(live.get(), checkpoint.state), "checkpoint restores");
    const double restore_ms = ms_since(restore_start);
    const double suffix_ms = prefill(live.get(), full, reuse, full.size());
    const auto restored_logits = logits_of(live.get(), vocab);
    const Tokens restored_greedy = greedy(live.get(), vocab, 8);

    // Reference with the same batch schedule: 0..B, then B..P+S (what a cold run with a capture at B decodes).
    auto split = make(model.get());
    prefill(split.get(), full, 0, boundary);
    prefill(split.get(), full, boundary, full.size());
    const auto split_logits = logits_of(split.get(), vocab);
    const Tokens split_greedy = greedy(split.get(), vocab, 8);

    const auto error_between = [&](const std::vector<float> &a, const std::vector<float> &b, double &mean) {
        double worst = 0, sum = 0;
        for (int32_t i = 0; i < vocab; ++i) { const double d = std::fabs(static_cast<double>(a[i]) - b[i]); worst = std::max(worst, d); sum += d; }
        mean = sum / vocab;
        return worst;
    };
    double mean_restored = 0, mean_single = 0;
    const double max_restored = error_between(split_logits, restored_logits, mean_restored);
    const double max_single = error_between(cold_logits, restored_logits, mean_single);
    const bool same_greedy = split_greedy == restored_greedy;
    std::printf("prompt P=%zu boundary B=%zu\nreuse=%zu prefill=%zu bytes=%zu\n", prompt.size(), boundary, reuse, full.size() - reuse, state.size());
    std::printf("timings ms: cold P+S single pass=%.0f step1 P=%.0f restore=%.0f suffix S=%.0f\n", cold_ms, step1_ms, restore_ms, suffix_ms);
    std::printf("restored vs same-schedule cold: max abs err=%.3g mean abs err=%.3g argmax equal=%d greedy8 equal=%d\n", max_restored,
                mean_restored, argmax(split_logits.data(), vocab) == argmax(restored_logits.data(), vocab) ? 1 : 0, same_greedy ? 1 : 0);
    std::printf("restored vs single-pass cold: max abs err=%.3g mean abs err=%.3g greedy8 equal=%d (batch split effect)\n", max_single,
                mean_single, cold_greedy == restored_greedy ? 1 : 0);
    expect(same_greedy, "greedy tokens after the checkpoint equal the same-schedule cold prefill");
    expect(max_restored <= 1e-5, "logits after the checkpoint equal the same-schedule cold prefill");
    llama_backend_free();
    return 0;
}
