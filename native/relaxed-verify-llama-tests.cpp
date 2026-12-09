// Host measurement with a real GGUF (argv[1]; optional prompt file argv[2]): relaxed verification (spec-judge.hpp) against
// plain greedy decoding. Reports relaxed accepts, greedy agreement with plain output, and the teacher-forced excess
// surprisal (nats at T = 1) of the relaxed output: the mean over its tokens of (top logit - emitted logit). Exact must match.
#include "speculative-decoder.hpp"
#include <algorithm>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <memory>
#include <sstream>
#include <string>
#include <utility>
#include <vector>

namespace {
using Tokens = std::vector<llama_token>;
constexpr int kGenerate = 96;
void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}
using ContextPtr = std::unique_ptr<llama_context, decltype(&llama_free)>;
ContextPtr make_context(llama_model *model) {
    auto params = llama_context_default_params();
    params.n_ctx = 4096; params.n_batch = params.n_ubatch = 512; params.n_rs_seq = 3;
    ContextPtr ctx(llama_init_from_model(model, params), llama_free);
    expect(ctx != nullptr, "context");
    return ctx;
}
void prefill(llama_context *ctx, const Tokens &prompt) {
    for (size_t at = 0; at < prompt.size(); at += 512) {
        const auto n = static_cast<int32_t>(std::min<size_t>(512, prompt.size() - at));
        expect(llama_decode(ctx, llama_batch_get_one(const_cast<llama_token *>(prompt.data() + at), n)) == 0, "prefill");
    }
}
// Plain greedy reference: one token per decode, the sampler's own choice.
Tokens plain_run(llama_model *model, const Tokens &prompt) {
    auto ctx = make_context(model);
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(llama_sampler_init_greedy(), llama_sampler_free);
    prefill(ctx.get(), prompt);
    Tokens out;
    for (int i = 0; i < kGenerate; ++i) {
        const llama_token token = llama_sampler_sample(sampler.get(), ctx.get(), -1);
        out.push_back(token);
        if (llama_vocab_is_eog(llama_model_get_vocab(model), token)) break;
        expect(llama_decode(ctx.get(), llama_batch_get_one(const_cast<llama_token *>(&token), 1)) == 0, "decode");
    }
    return out;
}
struct Run { Tokens out; double ms = 0; int drafted = 0, accepted = 0, relaxed = 0; };
Run speculative_run(llama_model *model, const Tokens &prompt, const SuffixIndex &history, VerifyPolicy policy) {
    auto ctx = make_context(model);
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(llama_sampler_init_greedy(), llama_sampler_free);
    prefill(ctx.get(), prompt);
    Tokens fed = prompt;
    SuffixIndex corpus = history;  // declared before the decoder: the decoder keeps a pointer to it and appends while drafting
    SpeculativeDecoder spec(ctx.get(), nullptr, fed, NgramDraftConfig{});
    spec.set_history(&corpus);
    spec.set_verify_policy(policy, 0);
    const llama_vocab *vocab = llama_model_get_vocab(model);
    Run run;
    const auto start = std::chrono::steady_clock::now();
    for (int i = 0; i < kGenerate; ++i) {
        const SpeculativeToken next = spec.next(sampler.get(), vocab, true, kGenerate - i);
        run.out.push_back(next.token);
        if (llama_vocab_is_eog(vocab, next.token)) break;
        if (!next.fed) spec.decode_plain(next.token);
    }
    run.ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count();
    run.drafted = spec.drafted(); run.accepted = spec.accepted(); run.relaxed = spec.stats().relaxed_accepts;
    return run;
}
// Teacher-forced mean excess surprisal (nats, T = 1) of `out` after `prompt`, and how many of its tokens are not the top.
std::pair<double, int> excess_of(llama_model *model, const Tokens &prompt, const Tokens &out) {
    auto ctx = make_context(model);
    Tokens seq = prompt;
    seq.insert(seq.end(), out.begin(), out.end());
    llama_batch batch = llama_batch_init(static_cast<int32_t>(seq.size()), 0, 1);
    for (size_t i = 0; i < seq.size(); ++i) {
        batch.token[i] = seq[i]; batch.pos[i] = static_cast<llama_pos>(i); batch.n_seq_id[i] = 1;
        batch.seq_id[i][0] = 0; batch.logits[i] = 1;
    }
    batch.n_tokens = static_cast<int32_t>(seq.size());
    expect(llama_decode(ctx.get(), batch) == 0, "teacher-forced decode");
    llama_batch_free(batch);
    const llama_vocab *vocab = llama_model_get_vocab(model);
    const int32_t vocabulary = llama_vocab_n_tokens(vocab);
    double total = 0; int off_top = 0;
    for (size_t j = 0; j < out.size(); ++j) {
        const float *row = llama_get_logits_ith(ctx.get(), static_cast<int32_t>(prompt.size() + j - 1));
        const double excess = excess_surprisal(row, vocabulary, out[j], 1.0f);
        total += excess;
        if (excess > 0) ++off_top;
    }
    return {out.empty() ? 0.0 : total / static_cast<double>(out.size()), off_top};
}
}  // namespace

int main(int argc, char **argv) {
    expect(argc >= 2, "usage: relaxed-verify-llama model.gguf [prompt.txt]");
    llama_backend_init();
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(argv[1], llama_model_default_params()), llama_model_free);
    expect(model != nullptr, "model load");
    std::string text = "<|im_start|>user\nCopia esattamente questo elenco e poi ripetilo una seconda volta identico:\n";
    for (int i = 1; i <= 8; ++i) text += "- elemento " + std::to_string(i) + ": il nodo locale accetta la richiesta in coda\n";
    text += "<|im_end|>\n<|im_start|>assistant\n";
    if (argc >= 3) { std::ifstream in(argv[2]); std::stringstream body; body << in.rdbuf(); text = body.str(); }
    Tokens prompt(text.size() + 8);
    prompt.resize(static_cast<size_t>(llama_tokenize(llama_model_get_vocab(model.get()), text.c_str(), static_cast<int32_t>(text.size()),
                                                     prompt.data(), static_cast<int32_t>(prompt.size()), true, true)));
    // The prompt itself is the only corpus: its lines are drafted again, and some drafts disagree with the model.
    SuffixIndex corpus;
    corpus.append(prompt);
    corpus.separator();
    const Tokens plain = plain_run(model.get(), prompt);
    const struct { const char *name; VerifyPolicy policy; } cases[] = {
        {"exact", VerifyPolicy::Exact}, {"balanced", VerifyPolicy::Balanced}, {"fast", VerifyPolicy::Fast}};
    for (const auto &c : cases) {
        const Run run = speculative_run(model.get(), prompt, corpus, c.policy);
        size_t same = 0;
        while (same < plain.size() && same < run.out.size() && plain[same] == run.out[same]) ++same;
        const auto [excess, off_top] = excess_of(model.get(), prompt, run.out);
        std::printf("policy=%s tokens=%zu drafted=%d accepted=%d relaxed=%d greedy_prefix=%zu/%zu excess_nats=%.4f off_top=%d ms=%.0f\n",
                    c.name, run.out.size(), run.drafted, run.accepted, run.relaxed, same, plain.size(), excess, off_top, run.ms);
        if (c.policy == VerifyPolicy::Exact) expect(run.out == plain, "exact verification equals plain greedy decoding");
    }
    return 0;
}
