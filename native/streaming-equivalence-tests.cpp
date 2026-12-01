// Host test (needs the patched llama build, see tools/streaming-host-tests.sh): streamed weights must give logits
// bit-identical to the mmap-resident run, for several resident/streamed splits, multi-ubatch prefill and telemetry.
#include "llama.h"
#include "streaming-setup.hpp"
#include "streaming-tiny-model.hpp"
#include "streaming-gguf.hpp"
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", message); std::exit(1); }
}

struct Run {
    std::vector<float> logits;     // one vocabulary row per decode call
    StreamDiagnostics diagnostics; // zero for the reference run
};

/** Decodes a fixed prompt and four single tokens; `budget` nullptr runs the reference (no streaming). */
static Run decode_run(const std::string &path, const uint64_t *budget, size_t ring_slots, uint32_t ubatch) {
    std::unique_ptr<StreamedWeights> weights;
    auto model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    model_params.load_mode = LLAMA_LOAD_MODE_MMAP;
    model_params.mmap_prefetch = false;
    if (budget) {
        weights = StreamedWeights::open(path, *budget, ring_slots);
        expect(weights != nullptr, "budget leaves something to stream");
        model_params.tensor_preset = StreamedWeights::tensor_preset;
        model_params.tensor_preset_user_data = weights.get();
    }
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(path.c_str(), model_params), llama_model_free);
    expect(model != nullptr, "model loads");
    auto context_params = llama_context_default_params();
    context_params.n_ctx = 64;
    context_params.n_batch = 16; // the prompt has six tokens; ubatch below splits it
    context_params.n_ubatch = ubatch;
    context_params.n_threads = 2;
    context_params.n_threads_batch = 2;
    if (weights) {
        context_params.cb_eval = streaming_eval_callback;
        context_params.cb_eval_user_data = weights.get();
    }
    std::unique_ptr<llama_context, decltype(&llama_free)> context(llama_init_from_model(model.get(), context_params), llama_free);
    expect(context != nullptr, "context initializes");
    Run run;
    const int32_t vocab_size = llama_vocab_n_tokens(llama_model_get_vocab(model.get()));
    std::vector<llama_token> prompt = {5, 9, 13, 2, 7, 11};
    const std::vector<llama_token> steps = {3, 17, 20, 4};
    auto collect = [&]() {
        const float *logits = llama_get_logits(context.get());
        run.logits.insert(run.logits.end(), logits, logits + vocab_size);
    };
    expect(llama_decode(context.get(), llama_batch_get_one(prompt.data(), static_cast<int32_t>(prompt.size()))) == 0, "prefill");
    collect();
    for (llama_token token : steps) {
        expect(llama_decode(context.get(), llama_batch_get_one(&token, 1)) == 0, "decode step");
        collect();
    }
    if (weights) run.diagnostics = weights->diagnostics();
    return run;
}

static void expect_identical(const Run &reference, const Run &streamed, const char *message) {
    expect(reference.logits.size() == streamed.logits.size(), "same logit count");
    double max_error = 0.0;
    for (size_t i = 0; i < reference.logits.size(); ++i) {
        max_error = std::max(max_error, static_cast<double>(std::fabs(reference.logits[i] - streamed.logits[i])));
    }
    std::printf("  %s: max abs error %.3g over %zu logits\n", message, max_error, streamed.logits.size());
    expect(std::memcmp(reference.logits.data(), streamed.logits.data(), reference.logits.size() * sizeof(float)) == 0, message);
}

int main() {
    const std::string path = "build/native-tests/streaming-equivalence.gguf";
    write_tiny_llama(path, TinyLlamaShape{});
    const Run reference = decode_run(path, nullptr, 0, 4);

    // Fixed bytes (embeddings, output, norms) and one block: budgets are chosen from the real layer map.
    const auto groups = group_layers(read_tensor_ranges(path));
    uint64_t fixed = 0, block = 0;
    for (const auto &group : groups) {
        if (group.layer < 0) fixed += group.bytes();
        else block = group.bytes();
    }
    // Ring of 3 slots, no resident block: every block is read on every sweep.
    const uint64_t none_resident = fixed + 3 * block;
    const Run all_streamed = decode_run(path, &none_resident, 3, 4);
    expect(all_streamed.diagnostics.streamed_layers == 6 && all_streamed.diagnostics.resident_layers == 0, "no resident block");
    expect_identical(reference, all_streamed, "all blocks streamed, ring of 3 matches mmap");

    // Ring of 2 slots, two resident blocks, four streamed: prefix residency with the shortest ring.
    const uint64_t two_resident = fixed + 2 * block + 2 * block;
    const Run mixed = decode_run(path, &two_resident, 2, 4);
    expect(mixed.diagnostics.resident_layers == 2 && mixed.diagnostics.streamed_layers == 4, "two resident blocks");
    expect_identical(reference, mixed, "two resident blocks and four streamed match mmap");

    // Telemetry: each sweep reads exactly the streamed bytes; prefill with ubatch 4 is two sweeps plus four steps.
    const auto &stats = mixed.diagnostics.stats;
    expect(stats.passes >= 6, "every sweep is counted (two prefill ubatches and four steps)");
    expect(stats.last_pass_bytes == mixed.diagnostics.streamed_bytes_per_pass, "a sweep reads exactly the streamed bytes");
    expect(stats.bytes_read >= stats.passes * mixed.diagnostics.streamed_bytes_per_pass, "bytes read cover all sweeps");
    std::printf("  telemetry: passes %llu, reads %llu, bytes/pass %llu, wait ns/pass %llu\n",
        static_cast<unsigned long long>(stats.passes), static_cast<unsigned long long>(stats.reads),
        static_cast<unsigned long long>(stats.last_pass_bytes), static_cast<unsigned long long>(stats.last_pass_wait_ns));

    // Single ubatch (whole prompt in one sweep) must agree too.
    const Run single_ubatch = decode_run(path, &none_resident, 3, 16);
    expect_identical(reference, single_ubatch, "single-ubatch prefill matches mmap");

    // A read failure must stop the decode, never return logits computed from stale slots.
    const std::string broken = "build/native-tests/streaming-equivalence-broken.gguf";
    std::filesystem::copy_file(path, broken, std::filesystem::copy_options::overwrite_existing);
    auto weights = StreamedWeights::open(broken, none_resident, 3);
    auto model_params = llama_model_default_params();
    model_params.load_mode = LLAMA_LOAD_MODE_MMAP;
    model_params.mmap_prefetch = false;
    model_params.tensor_preset = StreamedWeights::tensor_preset;
    model_params.tensor_preset_user_data = weights.get();
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(broken.c_str(), model_params), llama_model_free);
    auto context_params = llama_context_default_params();
    context_params.n_ctx = 64;
    context_params.cb_eval = streaming_eval_callback;
    context_params.cb_eval_user_data = weights.get();
    std::unique_ptr<llama_context, decltype(&llama_free)> context(llama_init_from_model(model.get(), context_params), llama_free);
    std::filesystem::resize_file(broken, 4096); // the streamed reads now fail
    bool failed = false, thrown = false;
    std::vector<llama_token> probe = {5, 9};
    try {
        failed = llama_decode(context.get(), llama_batch_get_one(probe.data(), 2)) != 0;
    } catch (const std::runtime_error &) {
        failed = thrown = true;
    }
    expect(failed, "a failed streamed read stops the decode");
    std::printf("  failed streamed read: %s\n", thrown ? "runtime_error propagated out of llama_decode" : "llama_decode returned an error");
    std::filesystem::remove(broken);
    std::filesystem::remove(path);
    std::puts("streaming equivalence tests passed");
    return 0;
}
