// Host test (needs the patched llama build, see tools/streaming-host-tests.sh): in expert mapping mode the non-expert
// tensors are streamed-weight copies, the experts stay in llama's mapping, and logits are bit-identical to a plain mmap
// load (both without repacking). Also checks the fail-closed dense fallback and the decode telemetry.
#include "decode-meter.hpp"
#include "llama.h"
#include "streaming-gguf.hpp"
#include "streaming-tiny-model.hpp"
#include "stream-weights.hpp"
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

/** Loads `path` through llama's mmap path; with `weights` the non-expert tensors come from it. Returns all logits. */
static std::vector<float> decode_logits(const std::string &path, StreamedWeights *weights) {
    auto model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    model_params.use_extra_bufts = false; // as in the product's streamed loads: no repack copy of the expert matrices
    model_params.load_mode = LLAMA_LOAD_MODE_MMAP;
    model_params.mmap_prefetch = false;
    if (weights) {
        model_params.tensor_preset = StreamedWeights::tensor_preset;
        model_params.tensor_preset_user_data = weights;
    }
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(path.c_str(), model_params), llama_model_free);
    expect(model != nullptr, "model loads");
    auto context_params = llama_context_default_params();
    context_params.n_ctx = 64;
    context_params.n_batch = 16;
    context_params.n_ubatch = 16;
    context_params.n_threads = 2;
    context_params.n_threads_batch = 2;
    std::unique_ptr<llama_context, decltype(&llama_free)> context(llama_init_from_model(model.get(), context_params), llama_free);
    expect(context != nullptr, "context initializes");
    const int32_t vocab_size = llama_vocab_n_tokens(llama_model_get_vocab(model.get()));
    std::vector<float> logits;
    auto collect = [&]() {
        const float *row = llama_get_logits(context.get());
        logits.insert(logits.end(), row, row + vocab_size);
    };
    std::vector<llama_token> prompt = {5, 9, 13, 2, 7, 11};
    expect(decode_metered(context.get(), weights, llama_batch_get_one(prompt.data(), static_cast<int32_t>(prompt.size()))) == 0, "prefill");
    collect();
    for (llama_token token : std::vector<llama_token>{3, 17, 20, 4}) {
        expect(decode_metered(context.get(), weights, llama_batch_get_one(&token, 1)) == 0, "decode step");
        collect();
    }
    return logits;
}

int main() {
    const std::filesystem::path dir = std::filesystem::temp_directory_path() / "nodellm-moe-test";
    std::filesystem::create_directories(dir);
    const std::string path = write_tiny_moe((dir / "tiny-olmoe.gguf").string(), TinyMoeShape{});

    // Sizes (bytes, F32): non-expert 286976, experts 393216 (4 layers), whole model 680192. Budget 300000 fits the
    // non-expert part but not the whole model, so the mixture is mapped.
    const uint64_t budget = 300000;
    const std::vector<float> reference = decode_logits(path, nullptr);
    auto weights = StreamedWeights::open(path, budget, 3);
    expect(weights != nullptr, "a mixture that does not fit whole is mapped, not loaded");
    const StreamDiagnostics planned = weights->diagnostics();
    expect(planned.expert_mapping == 1 && planned.streamed_layers == 0 && planned.ring_slots == 0, "expert mapping, no ring");
    expect(planned.resident_bytes == 286976 && planned.mapped_expert_bytes == 393216, "resident and mapped byte counts");
    expect(StreamedWeights::tensor_preset("blk.0.ffn_gate_exps.weight", weights.get()) == nullptr, "experts are not preset");
    expect(StreamedWeights::tensor_preset("blk.0.attn_q.weight", weights.get()) != nullptr, "attention is resident");

    const std::vector<float> mapped = decode_logits(path, weights.get());
    expect(mapped.size() == reference.size(), "same logit count");
    expect(std::memcmp(reference.data(), mapped.data(), reference.size() * sizeof(float)) == 0, "expert mapping matches mmap bit for bit");
    const StreamDiagnostics after = weights->diagnostics();
    expect(after.decode_tokens == 10, "telemetry counts prefill and decode tokens");
    std::printf("  expert mapping: %zu logits identical, resident %llu B, mapped %llu B, tokens %llu\n", mapped.size(),
        static_cast<unsigned long long>(after.resident_bytes), static_cast<unsigned long long>(after.mapped_expert_bytes),
        static_cast<unsigned long long>(after.decode_tokens));

    // Too small for the resident part and for streaming: refused with a plain message, never loaded past the budget.
    bool refused = false;
    try { StreamedWeights::open(path, 200000, 3); } catch (const std::runtime_error &error) {
        refused = std::strstr(error.what(), "Not enough free RAM to stream this model") != nullptr;
    }
    expect(refused, "a budget below the resident part and the ring is refused");
    std::filesystem::remove_all(dir);
    std::puts("streaming MoE tests passed");
    return 0;
}
