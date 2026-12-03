// Drafter instrumentation on the host with a real GGUF (Qwen3.5-2B with its MTP block):
//   draft-bench gen  model.gguf prompts_dir out_dir   plain greedy streams (prompt + output tokens) per prompt type
//   draft-bench cost model.gguf prompts_dir           batch decode cost for 1..8 rows, rollback and MTP step cost
//   draft-bench live model.gguf prompts_dir [k]       speculative decoder with MTP drafts: histogram and time split
#include "ggml-backend.h"
#include "mtp-draft.hpp"
#include "decode-meter.hpp"
#include "speculative-decoder.hpp"
#include "draft-bench-util.hpp"
#include <cstdio>
#include <cstdlib>
#include <memory>

using namespace draft_bench;

namespace {
llama_context_params bench_params() {
    auto params = llama_context_default_params();
    params.n_ctx = 4096; params.n_batch = params.n_ubatch = 512;
    params.n_outputs_max = 9; params.n_rs_seq = 8;
    return params;
}

void generate(llama_model *model, const std::string &dir, const std::string &out) {
    for (const auto &name : prompt_names(dir)) {
        Session s(model, bench_params(), false);
        Tokens prompt = tokenize(model, read_file(dir + "/" + name + ".txt")), all = prompt;
        s.prefill(prompt);
        std::vector<double> ms;
        for (int i = 0; i < 192; ++i) {
            const double t0 = now_ms();
            llama_token token = llama_sampler_sample(s.sampler.get(), s.ctx.get(), -1);
            if (llama_vocab_is_eog(s.vocab, token)) break;
            s.decode(&token, 1);
            ms.push_back(now_ms() - t0);
            all.push_back(token);
        }
        write_tokens(out + "/" + name + ".tok", prompt.size(), all);
        std::printf("gen %s: prompt %zu, out %zu, step median %.1f ms\n", name.c_str(), prompt.size(), all.size() - prompt.size(), median(ms));
    }
}

void cost(llama_model *model, const std::string &dir) {
    Session s(model, bench_params(), true);
    Tokens prompt = tokenize(model, read_file(dir + "/chat.txt"));
    s.prefill(prompt);
    llama_token tok = prompt.back();
    llama_memory_t mem = llama_get_memory(s.ctx.get());
    double single = 1;
    for (int k = 1; k <= 9; ++k) {
        std::vector<double> ms, rb;
        for (int rep = 0; rep < 7; ++rep) {
            const llama_pos base = llama_memory_seq_pos_max(mem, 0) + 1;
            Tokens batch(static_cast<size_t>(k), tok);
            const double t0 = now_ms();
            s.decode_logits(batch.data(), k);
            const double t1 = now_ms();
            llama_memory_seq_rm(mem, 0, base, -1);
            rb.push_back(now_ms() - t1); ms.push_back(t1 - t0);
        }
        if (k == 1) single = median(ms);
        std::printf("cost batch=%d verify median %.1f ms (x%.2f of 1 row) rollback %.2f ms\n", k, median(ms), median(ms) / single, median(rb));
    }
    for (int steps = 1; steps <= 3; ++steps) {
        std::vector<double> ms;
        for (int rep = 0; rep < 7; ++rep) { const double t0 = now_ms(); s.mtp->draft(tok, steps); ms.push_back(now_ms() - t0); }
        std::printf("cost mtp draft %d step(s): median %.1f ms\n", steps, median(ms));
    }
    const size_t state = llama_state_seq_get_size_ext(s.ctx.get(), 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY);
    std::vector<uint8_t> buf(state);
    const double t0 = now_ms();
    llama_state_seq_get_data_ext(s.ctx.get(), buf.data(), state, 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY);
    std::printf("cost recurrent snapshot %.1f MiB, copy %.2f ms\n", state / 1048576.0, now_ms() - t0);
}

void live(llama_model *model, const std::string &dir, int k, const std::string &tokdir) {
    for (const auto &name : prompt_names(dir)) {
        Tokens prompt = tokenize(model, read_file(dir + "/" + name + ".txt"));
        if (name.rfind("hist-", 0) == 0 || (getenv("DRAFT_ONLY") && name != getenv("DRAFT_ONLY"))) continue;
        const int budget = getenv("DRAFT_TOKENS") ? std::atoi(getenv("DRAFT_TOKENS")) : 192;
        {   // plain decode reference: no speculation, no draft source
            Session s(model, bench_params(), false);
            s.prefill(prompt);
            const double t0 = now_ms();
            int n = 0;
            for (; n < budget; ++n) {
                llama_token t = llama_sampler_sample(s.sampler.get(), s.ctx.get(), -1);
                if (llama_vocab_is_eog(s.vocab, t)) break;
                s.decode(&t, 1);
            }
            std::printf("live %s plain: %d tok in %.0f ms (%.2f t/s)\n", name.c_str(), n, now_ms() - t0, n * 1000.0 / (now_ms() - t0));
        }
        for (int combo = 0; combo < 4; ++combo) {
            const int mtp = combo & 1, hist = combo >> 1;
            SuffixIndex history;
            size_t hp = 0; Tokens ht;
            if (hist && read_tokens(tokdir + "/hist-" + name + ".tok", hp, ht)) { history.append(ht); history.separator(); }
            Session s(model, bench_params(), mtp == 1);
            s.prefill(prompt);
            Tokens fed = prompt;
            NgramDraftConfig config; config.max_draft = k;
            SpeculativeDecoder spec(s.ctx.get(), nullptr, fed, config);
            if (hist) spec.set_history(&history);
            const double t0 = now_ms();
            int produced = 0;
            for (; produced < budget; ++produced) {
                SpeculativeToken next = spec.next(s.sampler.get(), s.vocab, true);
                if (llama_vocab_is_eog(s.vocab, next.token)) break;
                if (!next.fed) { s.decode(&next.token, 1); fed.push_back(next.token); }
            }
            const auto &st = spec.stats();
            std::printf("live %s %s k=%d: %d tok in %.0f ms (%.2f t/s), batches %d empty %d drafted %d accepted %d | draft %.0f verify %.0f rollback %.0f ms | hist",
                        name.c_str(), mtp ? (hist ? "mtp+hist" : "mtp") : (hist ? "hist" : "suffix"), k, produced, now_ms() - t0, produced * 1000.0 / (now_ms() - t0), st.batches, st.empty_drafts, spec.drafted(),
                        spec.accepted(), st.draft_ms, st.verify_ms, st.rollback_ms);
            for (int i = 0; i <= k; ++i) std::printf(" %d", st.accepted_histogram[static_cast<size_t>(i)]);
            std::printf("\n");
        }
    }
}
}  // namespace

int main(int argc, char **argv) {
    if (argc < 4) { std::fprintf(stderr, "usage: draft-bench gen|cost|live model dir [out|k]\n"); return 2; }
    llama_backend_init();
    if (const char *dir = getenv("DRAFT_BACKENDS")) ggml_backend_load_all_from_path(dir); else ggml_backend_load_all();
    auto mp = llama_model_default_params();
    mp.load_mtp = true;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(argv[2], mp), llama_model_free);
    const std::string mode = argv[1];
    if (!model) return 1;
    if (mode == "gen") generate(model.get(), argv[3], argv[4]);
    if (mode == "tokenize") tokenize_logs(model.get(), argv[3], argv[4]);
    if (mode == "cost") cost(model.get(), argv[3]);
    if (mode == "live") live(model.get(), argv[3], argc > 4 ? std::atoi(argv[4]) : 3, argc > 5 ? argv[5] : argv[3]);
    return 0;
}
