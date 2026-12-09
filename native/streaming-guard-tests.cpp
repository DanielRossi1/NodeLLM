// Host test (needs the patched llama build, see tools/streaming-host-tests.sh): block streaming fails closed.
// decode_metered accepts a decode only after one complete, ordered marker sweep; without the callback (no markers) it
// returns kDecodeUnverified instead of logits from unfilled slots; the callback rejects out-of-order markers and ring
// tensors read outside their block before any kernel runs.
#include "decode-meter.hpp"
#include "llama.h"
#include "streaming-gguf.hpp"
#include "streaming-setup.hpp"
#include "streaming-tiny-model.hpp"
#include <cstdio>
#include <cstdlib>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", message); std::exit(1); }
}

using Model = std::unique_ptr<llama_model, decltype(&llama_model_free)>;
using Context = std::unique_ptr<llama_context, decltype(&llama_free)>;

static Context make_context(llama_model *model, StreamedWeights *weights, bool with_callback) {
    auto params = llama_context_default_params();
    params.n_ctx = 64; params.n_batch = 16; params.n_ubatch = 4; params.n_threads = 2; params.n_threads_batch = 2;
    if (with_callback) { params.cb_eval = streaming_eval_callback; params.cb_eval_user_data = weights; }
    return Context(llama_init_from_model(model, params), llama_free);
}

static ggml_tensor *named(ggml_context *ctx, const char *name, void *data) {
    ggml_tensor *tensor = ggml_new_tensor_1d(ctx, GGML_TYPE_F32, 4);
    ggml_set_name(tensor, name);
    if (data) tensor->data = data;
    return tensor;
}

template <typename F> static bool throws(F &&function) {
    try { function(); } catch (const std::runtime_error &) { return true; }
    return false;
}

int main() {
    const std::string path = "build/native-tests/streaming-guard.gguf";
    write_tiny_llama(path, TinyLlamaShape{});
    uint64_t fixed = 0, block = 0;
    for (const auto &group : group_layers(read_tensor_ranges(path))) {
        if (group.layer < 0) fixed += group.bytes(); else block = group.bytes();
    }
    const uint64_t budget = fixed + 3 * block;
    auto weights = StreamedWeights::open(path, budget, 3);
    expect(weights != nullptr && weights->streams_blocks(), "blocks are streamed");
    auto params = llama_model_default_params();
    params.n_gpu_layers = 0; params.load_mode = LLAMA_LOAD_MODE_MMAP; params.mmap_prefetch = false;
    params.tensor_preset = StreamedWeights::tensor_preset; params.tensor_preset_user_data = weights.get();
    Model model(llama_model_load_from_file(path.c_str(), params), llama_model_free);
    expect(model != nullptr, "model loads");
    std::vector<llama_token> prompt = {5, 9, 13, 2, 7, 11}, one = {3};

    // 1. With the callback every decode is verified and counted: six tokens at ubatch 4 are two sweeps, then one per token.
    Context good = make_context(model.get(), weights.get(), true);
    expect(decode_metered(good.get(), weights.get(), llama_batch_get_one(prompt.data(), 6)) == 0, "prefill is verified");
    expect(weights->diagnostics().stats.passes == 2, "two sweeps for two ubatches");
    expect(decode_metered(good.get(), weights.get(), llama_batch_get_one(one.data(), 1)) == 0, "decode is verified");
    expect(weights->diagnostics().stats.passes == 3, "one sweep per token");

    // 2. Without the callback no marker is ever seen: the decode must not be reported as successful.
    Context blind = make_context(model.get(), weights.get(), false);
    const int status = decode_metered(blind.get(), weights.get(), llama_batch_get_one(prompt.data(), 6));
    expect(status == StreamedWeights::kDecodeUnverified, "a decode without block markers fails closed");

    // 3. The callback itself: ask-time order and ring-read checks.
    ggml_context *ctx = ggml_init({ 1u << 20, nullptr, false });
    weights->begin_decode();
    ggml_tensor *marker1 = named(ctx, "attn_norm-1", nullptr), *marker0 = named(ctx, "attn_norm-0", nullptr);
    expect(throws([&] { streaming_eval_callback(marker1, true, weights.get()); }), "marker 1 before marker 0 is refused");
    weights->begin_decode();
    expect(streaming_eval_callback(marker0, true, weights.get()), "marker 0 asks for a split");
    expect(streaming_eval_callback(marker0, false, weights.get()), "marker 0 completes");
    void *slot_data = StreamedWeights::tensor_preset("blk.1.attn_q.weight", weights.get());
    expect(slot_data && weights->in_ring(slot_data), "a streamed tensor lives in the ring");
    ggml_tensor *reader = named(ctx, "node", nullptr);
    reader->src[0] = named(ctx, "blk.1.attn_q.weight", slot_data);
    expect(throws([&] { streaming_eval_callback(reader, true, weights.get()); }), "reading block 1 under marker 0 is refused");
    ggml_tensor *view = named(ctx, "unrelated (view)", slot_data);
    view->view_src = reader->src[0];
    reader->src[0] = view;
    expect(throws([&] { streaming_eval_callback(reader, true, weights.get()); }), "a view is traced to its source tensor");
    ggml_tensor *resident = named(ctx, "token_embd.weight", nullptr);
    reader->src[0] = resident;
    expect(!streaming_eval_callback(reader, true, weights.get()), "a tensor outside the ring is not checked");
    ggml_free(ctx);
    std::puts("streaming guard tests passed: verified decodes, fail-closed without markers, order and ring-read checks");
    return 0;
}
