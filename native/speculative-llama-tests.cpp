// Host test with a real GGUF (argv[1]): greedy speculative decoding (speculative-decoder.hpp) must emit exactly the
// tokens of plain decoding, for transformers and hybrid recurrent models alike. Prints acceptance and wall time.
#include "speculative-decoder.hpp"
#include <algorithm>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <sstream>
#include <memory>
#include <string>
#include <vector>

namespace {
using Tokens = std::vector<llama_token>;
int kGenerate = 96;

void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}

struct Run { Tokens out; double ms = 0; int drafted = 0, accepted = 0; };

Run generate(llama_model *model, const Tokens &prompt, bool speculative, SuffixIndex *history = nullptr, bool drain = false) {
    auto params = llama_context_default_params();
    params.n_ctx = 4096; params.n_batch = params.n_ubatch = 512;
    params.n_rs_seq = getenv("SPEC_RS") ? std::atoi(getenv("SPEC_RS")) : 3;  // per-token recurrent snapshots for draft rollback
    std::unique_ptr<llama_context, decltype(&llama_free)> ctx(llama_init_from_model(model, params), llama_free);
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(llama_sampler_init_greedy(), llama_sampler_free);
    expect(ctx != nullptr, "context");
    for (size_t at = 0; at < prompt.size(); at += 512) {
        const auto n = static_cast<int32_t>(std::min<size_t>(512, prompt.size() - at));
        expect(llama_decode(ctx.get(), llama_batch_get_one(const_cast<llama_token *>(prompt.data() + at), n)) == 0, "prefill");
    }
    Tokens fed = prompt;
    NgramDraftConfig config;
    if (const char *v = getenv("SPEC_NMIN")) config.ngram_min = std::atoi(v);
    if (const char *v = getenv("SPEC_K")) config.max_draft = std::atoi(v);
    SpeculativeDecoder spec(ctx.get(), nullptr, fed, config);
    if (history) spec.set_history(history);
    const llama_vocab *vocab = llama_model_get_vocab(model);
    Run run;
    const auto start = std::chrono::steady_clock::now();
    for (int i = 0; i < kGenerate; ++i) {
        const bool buffered = spec.has_buffered(); const int batches = spec.stats().batches;
        // drain: a latched </think> close blocks new batches (allow_draft = false) until everything buffered is handed out.
        SpeculativeToken next = speculative ? spec.next(sampler.get(), vocab, !(drain && buffered), kGenerate - i)
                                            : SpeculativeToken{llama_sampler_sample(sampler.get(), ctx.get(), -1), false};
        if (speculative && drain && buffered) expect(spec.stats().batches == batches, "no verify batch while draining");
        run.out.push_back(next.token);
        if (llama_vocab_is_eog(vocab, next.token)) break;
        if (!next.fed && speculative) spec.decode_plain(next.token);
        else if (!next.fed) {
            expect(llama_decode(ctx.get(), llama_batch_get_one(&next.token, 1)) == 0, "decode");
            fed.push_back(next.token);
        }
    }
    run.ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count();
    run.drafted = spec.drafted(); run.accepted = spec.accepted();
    expect(fed.size() <= prompt.size() + run.out.size(), "no token is decoded beyond the requested count");
    expect(!spec.has_buffered() || !speculative, "everything drawn was handed out or is the unused bonus");
    expect(static_cast<llama_pos>(fed.size()) == llama_memory_seq_pos_max(llama_get_memory(ctx.get()), 0) + 1, "fed tokens mirror the context");
    return run;
}
}  // namespace

int main(int argc, char **argv) {
    expect(argc >= 2, "usage: speculative-llama model.gguf");
    llama_backend_init();
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(argv[1], llama_model_default_params()), llama_model_free);
    expect(model != nullptr, "model load");
    std::string text = "<|im_start|>user\nCopia esattamente questo elenco e poi ripetilo una seconda volta identico:\n";
    for (int i = 1; i <= 8; ++i) text += "- elemento " + std::to_string(i) + ": il nodo locale accetta la richiesta in coda\n";
    text += "<|im_end|>\n<|im_start|>assistant\n";
    if (argc >= 3) {  // optional prompt file (raw, template applied) and token count, for on-device speed runs
        std::ifstream in(argv[2]); std::stringstream body; body << in.rdbuf(); text = body.str();
        if (argc >= 4) kGenerate = std::atoi(argv[3]);
    }
    Tokens prompt(text.size() + 8);
    prompt.resize(static_cast<size_t>(llama_tokenize(llama_model_get_vocab(model.get()), text.c_str(), static_cast<int32_t>(text.size()),
                                                     prompt.data(), static_cast<int32_t>(prompt.size()), true, true)));
    const Run plain = generate(model.get(), prompt, false);
    const Run spec = generate(model.get(), prompt, true);
    std::printf("speculative: %zu tokens, drafted %d accepted %d, plain %.0f ms, speculative %.0f ms (x%.2f)\n",
                spec.out.size(), spec.drafted, spec.accepted, plain.ms, spec.ms, plain.ms / spec.ms);
    size_t same = 0;
    while (same < plain.out.size() && same < spec.out.size() && plain.out[same] == spec.out[same]) ++same;
    std::printf("identical prefix: %zu of %zu tokens\n", same, plain.out.size());
    expect(plain.out == spec.out, "speculative tokens identical to plain greedy decoding");
    // Session memory: an earlier conversation holding the same answer feeds the suffix index; output must not change.
    SuffixIndex history;
    history.append(prompt);
    history.append(plain.out);
    history.separator();
    const Run remembered = generate(model.get(), prompt, true, &history);
    std::printf("with history: drafted %d accepted %d (x%.2f)\n", remembered.drafted, remembered.accepted, plain.ms / remembered.ms);
    expect(plain.out == remembered.out, "history-assisted speculative tokens identical to plain greedy decoding");
    expect(remembered.accepted >= spec.accepted + (spec.accepted == 0 ? 8 : 0), "an earlier identical answer raises acceptance");
    // The caller's remaining count caps drafts and bonus: any shorter request yields exactly the plain prefix, and nothing
    // is decoded past it (checked inside generate()). History makes every step draft, so the caps are really exercised.
    const int full = kGenerate;
    for (int count : {1, 2, 3, 4, 5, 7, 12, 33}) {
        kGenerate = count;
        const Run cut = generate(model.get(), prompt, true, &history);
        expect(cut.out.size() == static_cast<size_t>(count) && std::equal(cut.out.begin(), cut.out.end(), plain.out.begin()),
               "a request of N tokens is the plain prefix of N tokens");
    }
    kGenerate = full;
    const Run drained = generate(model.get(), prompt, true, &history, true);
    expect(drained.out == plain.out && drained.accepted > 0, "draining buffered tokens before every new batch keeps the plain output");
    if (argc < 3) expect(spec.accepted > 0, "drafts accepted on a repetitive prompt");
    return 0;
}
