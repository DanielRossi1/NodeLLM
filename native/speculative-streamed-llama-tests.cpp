// Host test (needs the patched llama build, see tools/streaming-host-tests.sh): greedy speculative decoding over block-streamed
// weights must emit exactly the tokens of plain greedy decoding with mmap-resident weights, and a verify batch must read the
// streamed blocks once (passes < generated tokens). Usage: speculative-streamed-llama model.gguf
#include "decode-meter.hpp"
#include "speculative-decoder.hpp"
#include "streaming-gguf.hpp"
#include "streaming-layout.hpp"
#include "streaming-setup.hpp"
#include "stream-weights.hpp"
#include <algorithm>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <memory>
#include <string>
#include <vector>

namespace {
using Tokens = std::vector<llama_token>;
constexpr int kGenerate = 64;

void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}

// Budget that keeps the non-block tensors, two resident blocks and a ring of three slots: 24 of the 28 blocks are streamed.
uint64_t streamed_budget(const std::string &path) {
    uint64_t fixed = 0, block = 0;
    for (const auto &group : group_layers(read_graph_tensor_ranges(path))) {
        if (group.layer < 0) fixed += group.bytes();
        else block = std::max(block, group.bytes());
    }
    return fixed + 5 * block;
}

struct Run { Tokens out; int drafted = 0, accepted = 0; uint64_t passes = 0; double ms = 0; };

// One greedy generation. `weights` nullptr: resident mmap model. `speculative` false: every token is one decode.
Run generate(const std::string &path, const Tokens &prompt, bool streamed, bool speculative) {
    std::unique_ptr<StreamedWeights> weights;
    auto model_params = llama_model_default_params();
    model_params.load_mode = LLAMA_LOAD_MODE_MMAP;
    model_params.mmap_prefetch = false;
    model_params.use_extra_bufts = false; // as in the product's streamed loads (no repack): the reference uses the same kernels
    if (streamed) {
        weights = StreamedWeights::open(path, streamed_budget(path), 3);
        expect(weights && weights->streams_blocks(), "blocks are streamed");
        model_params.tensor_preset = StreamedWeights::tensor_preset;
        model_params.tensor_preset_user_data = weights.get();
    }
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(path.c_str(), model_params), llama_model_free);
    expect(model != nullptr, "model loads");
    auto params = llama_context_default_params();
    params.n_ctx = 1024; params.n_batch = params.n_ubatch = 512;
    params.n_rs_seq = 3;
    if (weights) { params.cb_eval = streaming_eval_callback; params.cb_eval_user_data = weights.get(); }
    std::unique_ptr<llama_context, decltype(&llama_free)> ctx(llama_init_from_model(model.get(), params), llama_free);
    expect(ctx != nullptr, "context");
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(llama_sampler_init_greedy(), llama_sampler_free);
    const auto start = std::chrono::steady_clock::now();
    Tokens fed = prompt;
    const int prefill_status = decode_metered(ctx.get(), weights.get(), llama_batch_get_one(fed.data(), static_cast<int32_t>(fed.size())));
    expect(prefill_status == 0, "prefill");
    SpeculativeDecoder spec(ctx.get(), weights.get(), fed, NgramDraftConfig{});
    const llama_vocab *vocab = llama_model_get_vocab(model.get());
    Run run;
    for (int i = 0; i < kGenerate; ++i) {
        SpeculativeToken next = speculative ? spec.next(sampler.get(), vocab, true, kGenerate - i)
                                            : SpeculativeToken{llama_sampler_sample(sampler.get(), ctx.get(), -1), false};
        run.out.push_back(next.token);
        if (llama_vocab_is_eog(vocab, next.token)) break;
        if (!next.fed && speculative) spec.decode_plain(next.token);
        else if (!next.fed) {
            expect(decode_metered(ctx.get(), weights.get(), llama_batch_get_one(&next.token, 1)) == 0, "decode");
            fed.push_back(next.token);
        }
    }
    run.drafted = spec.drafted(); run.accepted = spec.accepted();
    if (weights) run.passes = weights->diagnostics().stats.passes;
    run.ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count();
    return run;
}
}  // namespace

int main(int argc, char **argv) {
    expect(argc >= 2, "usage: speculative-streamed-llama model.gguf");
    llama_backend_init();
    const std::string path = argv[1];
    // Repetitive text: the suffix drafter finds continuations inside the prompt, so verify batches really run.
    std::string text;
    for (int i = 1; i <= 10; ++i) text += "Lista " + std::to_string(i % 3) + ": il nodo locale accetta la richiesta in coda. ";
    Tokens prompt(text.size() + 8);
    std::unique_ptr<llama_model, decltype(&llama_model_free)> probe(llama_model_load_from_file(path.c_str(), llama_model_default_params()), llama_model_free);
    expect(probe != nullptr, "model load");
    prompt.resize(static_cast<size_t>(llama_tokenize(llama_model_get_vocab(probe.get()), text.c_str(), static_cast<int32_t>(text.size()),
                                                     prompt.data(), static_cast<int32_t>(prompt.size()), true, true)));
    probe.reset();

    const Run reference = generate(path, prompt, false, false);
    const Run streamed_plain = generate(path, prompt, true, false);
    expect(streamed_plain.out == reference.out, "streamed plain decoding matches mmap");
    const Run streamed_spec = generate(path, prompt, true, true);
    std::printf("streamed speculative: %zu tokens, drafted %d accepted %d, ring passes %llu\n", streamed_spec.out.size(),
                streamed_spec.drafted, streamed_spec.accepted, static_cast<unsigned long long>(streamed_spec.passes));
    expect(streamed_spec.out == reference.out, "streamed speculative tokens identical to mmap greedy decoding");
    expect(streamed_spec.accepted > 0, "drafts were accepted, so verify batches ran over streamed blocks");
    expect(streamed_spec.passes < streamed_spec.out.size(), "verify batches read the streamed blocks fewer times than tokens");
    std::printf("timing (ms, prefill included): mmap plain %.0f, streamed plain %.0f, streamed speculative %.0f\n", reference.ms,
                streamed_plain.ms, streamed_spec.ms);
    std::puts("speculative over streamed weights tests passed");
    return 0;
}
