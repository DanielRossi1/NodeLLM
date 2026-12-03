// Host test with a real GGUF that holds an MTP (NextN) block, argv[1]: greedy speculative decoding with MTP drafts
// (mtp-draft.hpp bound through context-drafter.hpp) must emit exactly the tokens of plain decoding. Prints drafted,
// accepted and wall time for a repetitive and a free-form prompt. Skips (exit 0) when the file has no MTP block.
// A batched verification row may differ from a single-token decode by float rounding (seen on Qwen3.5 Q4_K_M with
// perfect oracle drafts too, so not caused by MTP): outputs may part only at a near-tie of the plain logits.
#include "mtp-draft.hpp"
#include "decode-meter.hpp"
#include "speculative-decoder.hpp"
#include <algorithm>
#include <functional>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <memory>
#include <string>
#include <vector>

namespace {
using Tokens = std::vector<llama_token>;
constexpr int kGenerate = 96;
constexpr float kNearTie = 0.5f;  // top-1 minus top-2 logit below this counts as a numerical tie (0.31 seen on x86 Q4_K_M)

void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}

struct Run { std::vector<float> margin; Tokens out; double ms = 0; int drafted = 0, accepted = 0; };

llama_context_params test_params() {
    auto params = llama_context_default_params();
    params.n_ctx = 4096; params.n_batch = params.n_ubatch = 512;
    params.n_outputs_max = 4;  // as engine-memory.cpp: verification reads at most draft + 1 rows
    params.n_rs_seq = 3;       // per-token recurrent snapshots for draft rollback
    return params;
}

// Plain run: no draft source and NextN output off, the reference. MTP run: the draft source is bound before the
// prompt, so every decode below (decode_metered) is mirrored into the MTP context.
Run generate(llama_model *model, const Tokens &prompt, bool mtp) {
    const auto params = test_params();
    std::unique_ptr<llama_context, decltype(&llama_free)> ctx(llama_init_from_model(model, params), llama_free);
    expect(ctx != nullptr, "context");
    std::unique_ptr<MtpDraft> draft = mtp ? MtpDraft::create(ctx.get(), params) : nullptr;
    expect(!mtp || draft != nullptr, "MTP draft context");
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(llama_sampler_init_greedy(), llama_sampler_free);
    for (size_t at = 0; at < prompt.size(); at += 512) {
        const auto n = static_cast<int32_t>(std::min<size_t>(512, prompt.size() - at));
        expect(decode_metered(ctx.get(), nullptr, llama_batch_get_one(const_cast<llama_token *>(prompt.data() + at), n)) == 0, "prefill");
    }
    Tokens fed = prompt;
    NgramDraftConfig config;
    if (const char *k = getenv("SPEC_K")) config.max_draft = atoi(k);
    SpeculativeDecoder spec(ctx.get(), nullptr, fed, config);
    const llama_vocab *vocab = llama_model_get_vocab(model);
    Run run;
    const auto start = std::chrono::steady_clock::now();
    for (int i = 0; i < kGenerate; ++i) {
        SpeculativeToken next = mtp ? spec.next(sampler.get(), vocab, true)
                                    : SpeculativeToken{llama_sampler_sample(sampler.get(), ctx.get(), -1), false};
        if (!mtp) {  // reference margins: how close the plain greedy choice was at every step
            const float *logits = llama_get_logits_ith(ctx.get(), -1);
            std::vector<float> top(logits, logits + llama_vocab_n_tokens(vocab));
            std::partial_sort(top.begin(), top.begin() + 2, top.end(), std::greater<float>());
            run.margin.push_back(top[0] - top[1]);
        }
        run.out.push_back(next.token);
        if (llama_vocab_is_eog(vocab, next.token)) break;
        if (!next.fed) {
            expect(decode_metered(ctx.get(), nullptr, llama_batch_get_one(&next.token, 1)) == 0, "decode");
            fed.push_back(next.token);
        }
    }
    run.ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count();
    run.drafted = spec.drafted(); run.accepted = spec.accepted();
    expect(static_cast<llama_pos>(fed.size()) == llama_memory_seq_pos_max(llama_get_memory(ctx.get()), 0) + 1, "fed tokens mirror the context");
    return run;
}

Tokens tokenize(const llama_model *model, const std::string &text) {
    Tokens tokens(text.size() + 8);
    tokens.resize(static_cast<size_t>(llama_tokenize(llama_model_get_vocab(model), text.c_str(), static_cast<int32_t>(text.size()),
                                                     tokens.data(), static_cast<int32_t>(tokens.size()), true, true)));
    return tokens;
}

void compare(llama_model *model, const char *label, const std::string &text) {
    const Tokens prompt = tokenize(model, text);
    const Run plain = generate(model, prompt, false);
    const Run mtp = generate(model, prompt, true);
    size_t same = 0;
    while (same < plain.out.size() && same < mtp.out.size() && plain.out[same] == mtp.out[same]) ++same;
    std::printf("mtp %s: %zu tokens, drafted %d accepted %d (%.0f%%), plain %.0f ms, mtp %.0f ms (x%.2f), identical %zu/%zu\n",
                label, mtp.out.size(), mtp.drafted, mtp.accepted, mtp.drafted ? 100.0 * mtp.accepted / mtp.drafted : 0.0,
                plain.ms, mtp.ms, plain.ms / mtp.ms, same, plain.out.size());
    if (plain.out != mtp.out) {
        const float margin = same < plain.margin.size() ? plain.margin[same] : 0.0f;
        std::printf("mtp %s: first difference at %zu, plain top1-top2 margin %.4f\n", label, same, margin);
        expect(same < plain.margin.size() && margin < kNearTie, "MTP speculative tokens identical to plain greedy up to a near-tie");
    }
    expect(mtp.drafted > 0, "the MTP head drafted");
}
}  // namespace

int main(int argc, char **argv) {
    expect(argc >= 2, "usage: mtp-draft-llama model.gguf");
    if (!std::ifstream(argv[1]).good() || !gguf_has_mtp_head(argv[1])) {
        std::printf("mtp draft test skipped: %s is absent or has no MTP block\n", argv[1]);
        return 0;
    }
    llama_backend_init();
    auto model_params = llama_model_default_params();
    model_params.load_mtp = true;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(argv[1], model_params), llama_model_free);
    expect(model != nullptr, "model load");
    std::string list = "<|im_start|>user\nCopia esattamente questo elenco e poi ripetilo una seconda volta identico:\n";
    for (int i = 1; i <= 8; ++i) list += "- elemento " + std::to_string(i) + ": il nodo locale accetta la richiesta in coda\n";
    compare(model.get(), "repetitive", list + "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n");
    compare(model.get(), "free-form", "<|im_start|>user\nExplain in a few sentences why the sky is blue.<|im_end|>\n"
                                      "<|im_start|>assistant\n<think>\n\n</think>\n\n");
    return 0;
}
