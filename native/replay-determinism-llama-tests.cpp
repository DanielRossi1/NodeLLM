// Host test with a real GGUF (argv[1]): greedy output must not depend on how the prompt state was reached. One reused
// context serves requests that start cold, from a step checkpoint (state after the prompt prefix) or from a prefix snapshot,
// the layouts the engine alternates between for one owner (step-checkpoint-engine.cpp), and with different thread counts.
// Every request must emit exactly the tokens of the first cold request. Mismatch here means run-to-run drift in the app.
#include <llama.h>
#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <memory>
#include <string>
#include <vector>

namespace {
using Tokens = std::vector<llama_token>;
using Bytes = std::vector<uint8_t>;
constexpr int kGenerate = 48;
constexpr size_t kChunk = 64;

void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}

Bytes save(llama_context *ctx) {
    Bytes state(llama_state_seq_get_size_ext(ctx, 0, LLAMA_STATE_SEQ_FLAGS_NONE));
    expect(llama_state_seq_get_data_ext(ctx, state.data(), state.size(), 0, LLAMA_STATE_SEQ_FLAGS_NONE) == state.size(), "save");
    return state;
}

void load(llama_context *ctx, const Bytes &state) {
    llama_memory_clear(llama_get_memory(ctx), true);
    expect(llama_state_seq_set_data_ext(ctx, state.data(), state.size(), 0, LLAMA_STATE_SEQ_FLAGS_NONE) == state.size(), "restore");
}

void prefill(llama_context *ctx, const Tokens &prompt, size_t from, size_t to) {
    for (size_t at = from; at < to; at += kChunk) {
        const auto n = static_cast<int32_t>(std::min(kChunk, to - at));
        expect(llama_decode(ctx, llama_batch_get_one(const_cast<llama_token *>(prompt.data() + at), n)) == 0, "prefill");
    }
}

Tokens answer(llama_model *model, llama_context *ctx) {
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(llama_sampler_init_greedy(), llama_sampler_free);
    const llama_vocab *vocab = llama_model_get_vocab(model);
    Tokens out;
    for (int i = 0; i < kGenerate; ++i) {
        llama_token next = llama_sampler_sample(sampler.get(), ctx, -1);
        out.push_back(next);
        if (llama_vocab_is_eog(vocab, next)) break;
        expect(llama_decode(ctx, llama_batch_get_one(&next, 1)) == 0, "decode");
    }
    return out;
}
}  // namespace

int main(int argc, char **argv) {
    expect(argc >= 2, "usage: replay-determinism-llama model.gguf");
    llama_backend_init();
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(argv[1], llama_model_default_params()), llama_model_free);
    expect(model != nullptr, "model load");
    std::string text = "<|im_start|>system\n";
    for (int i = 0; i < 24; ++i) text += "Reply briefly on a phone and never invent facts. ";
    text += "<|im_end|>\n<|im_start|>user\nWrite a short poem about autumn rain.<|im_end|>\n<|im_start|>assistant\n";
    Tokens prompt(text.size() + 8);
    prompt.resize(static_cast<size_t>(llama_tokenize(llama_model_get_vocab(model.get()), text.c_str(), static_cast<int32_t>(text.size()),
                                                     prompt.data(), static_cast<int32_t>(prompt.size()), true, true)));
    expect(prompt.size() > 3 * kChunk, "prompt long enough to span several chunks");
    const size_t prefix = prompt.size() - 20, step = prompt.size() - 4;  // prefix snapshot and step checkpoint offsets
    auto params = llama_context_default_params();
    params.n_ctx = 1024; params.n_batch = params.n_ubatch = kChunk; params.n_rs_seq = 3;
    Tokens reference;
    for (int threads : {4, 1, 3}) {
        params.n_threads = params.n_threads_batch = threads;
        std::unique_ptr<llama_context, decltype(&llama_free)> ctx(llama_init_from_model(model.get(), params), llama_free);
        expect(ctx != nullptr, "context");
        llama_memory_clear(llama_get_memory(ctx.get()), true);
        prefill(ctx.get(), prompt, 0, prefix);
        const Bytes at_prefix = save(ctx.get());
        prefill(ctx.get(), prompt, prefix, step);
        const Bytes at_step = save(ctx.get());
        prefill(ctx.get(), prompt, step, prompt.size());
        Tokens cold = answer(model.get(), ctx.get());
        if (reference.empty()) reference = cold;
        expect(cold == reference, "cold request differs across thread counts");
        for (int request = 0; request < 4; ++request) {  // step checkpoint, prefix snapshot, alternating as in the engine
            if (request % 2 == 0) { load(ctx.get(), at_step); prefill(ctx.get(), prompt, step, prompt.size()); }
            else { load(ctx.get(), at_prefix); prefill(ctx.get(), prompt, prefix, prompt.size()); }
            expect(answer(model.get(), ctx.get()) == reference, request % 2 == 0 ? "restore from the step checkpoint differs from the cold run"
                                                                                  : "restore from the prefix snapshot differs from the cold run");
        }
        std::printf("threads %d: cold + 4 restored requests identical (%zu tokens)\n", threads, reference.size());
    }
    return 0;
}
