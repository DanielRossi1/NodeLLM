// Host test with a hybrid recurrent GGUF (argv[1], e.g. Qwen3.5): reading the recurrent states in place from the
// cache (native/patches/recurrent-inplace, LLAMA_RS_INPLACE) must give bit-identical logits to the gathered copy, for
// 1 and 4 parallel sequences, with and without rollback snapshots (n_rs_seq 0/3), across a partial batch and a
// snapshot rollback. Prints an FNV-1a hash of every run so libraries built without the patch can be compared too.
#include "ggml.h"
#include "llama.h"
#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

namespace {
using Tokens = std::vector<llama_token>;
constexpr int kSteps = 24;

void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}

int inplace_nodes = 0;
bool count_nodes(ggml_tensor *t, bool ask, void *) {
    if (ask && std::strcmp(ggml_op_desc(t), "GATED_DELTA_NET_INPLACE") == 0) ++inplace_nodes;
    return false;
}

struct Decoder {
    llama_context *ctx;
    int n_vocab;
    std::vector<float> logits;  // every logit row produced, in order
    std::vector<llama_pos> pos;
    std::vector<llama_token> next;  // greedy token of each sequence's latest logit row

    void decode(const std::vector<std::pair<int, Tokens>> &rows) {
        int n = 0;
        for (const auto &r : rows) n += static_cast<int>(r.second.size());
        llama_batch batch = llama_batch_init(n, 0, 1);
        for (const auto &[seq, tokens] : rows) {
            for (size_t i = 0; i < tokens.size(); ++i) {
                const int at = batch.n_tokens++;
                batch.token[at] = tokens[i]; batch.pos[at] = pos[seq]++;
                batch.n_seq_id[at] = 1; batch.seq_id[at][0] = seq; batch.logits[at] = i + 1 == tokens.size();
            }
        }
        expect(llama_decode(ctx, batch) == 0, "decode");
        for (int i = 0; i < batch.n_tokens; ++i) {
            if (!batch.logits[i]) continue;
            const float *row = llama_get_logits_ith(ctx, i);
            logits.insert(logits.end(), row, row + n_vocab);
            next[batch.seq_id[i][0]] = static_cast<llama_token>(std::max_element(row, row + n_vocab) - row);
        }
        llama_batch_free(batch);
    }
};

std::vector<float> run(llama_model *model, int n_par, int n_rs, bool inplace, bool probe = false) {
    setenv("LLAMA_RS_INPLACE", inplace ? "1" : "0", 1);
    auto params = llama_context_default_params();
    params.n_ctx = 2048; params.n_batch = params.n_ubatch = 512;
    params.n_seq_max = static_cast<uint32_t>(n_par); params.n_rs_seq = static_cast<uint32_t>(n_rs);
    params.n_threads = params.n_threads_batch = 4;
    if (probe) { params.cb_eval = count_nodes; inplace_nodes = 0; }
    llama_context *ctx = llama_init_from_model(model, params);
    expect(ctx != nullptr, "context");
    const llama_vocab *vocab = llama_model_get_vocab(model);
    Decoder d{ctx, llama_vocab_n_tokens(vocab), {}, std::vector<llama_pos>(n_par, 0), Tokens(n_par, 0)};
    std::vector<std::pair<int, Tokens>> rows;
    for (int s = 0; s < n_par; ++s) {
        std::string text = "<|im_start|>user\nSequence " + std::to_string(s) + ": count from " + std::to_string(3 * s + 1) +
                           std::string(static_cast<size_t>(s), '!') + " and explain why.<|im_end|>\n<|im_start|>assistant\n";
        Tokens t(text.size() + 8);
        t.resize(static_cast<size_t>(llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), t.data(),
                                                    static_cast<int32_t>(t.size()), true, true)));
        rows.push_back({s, t});
    }
    d.decode(rows);
    const int steps = probe ? 3 : kSteps;
    for (int step = 0; step < steps; ++step) {
        const Tokens next = d.next;
        rows.clear();
        if (n_rs > 0 && step == 8) {  // three tokens per sequence, then roll the last two back to snapshot 2
            for (int s = 0; s < n_par; ++s) rows.push_back({s, {next[s], next[s], 13}});
            d.decode(rows);
            for (int s = 0; s < n_par; ++s) {
                d.pos[s] -= 2;
                expect(llama_memory_seq_rm(llama_get_memory(ctx), s, d.pos[s], -1), "rollback");
            }
            for (int s = 0; s < n_par; ++s) d.next[s] = next[s];  // continue after the kept token
            continue;
        }
        const int active = (step == 12 && n_par > 1) ? n_par - 1 : n_par;  // one sequence sits out one step
        for (int s = 0; s < active; ++s) rows.push_back({s, {next[s]}});
        d.decode(rows);
    }
    llama_free(ctx);
    return d.logits;
}

uint64_t fnv(const std::vector<float> &v) {
    uint64_t h = 1469598103934665603ull;
    const auto *p = reinterpret_cast<const unsigned char *>(v.data());
    for (size_t i = 0; i < v.size() * sizeof(float); ++i) h = (h ^ p[i]) * 1099511628211ull;
    return h;
}
}  // namespace

int main(int argc, char **argv) {
    expect(argc >= 2, "usage: recurrent-inplace-llama model.gguf");
    llama_backend_init();
    llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
    llama_model *model = llama_model_load_from_file(argv[1], llama_model_default_params());
    if (model == nullptr) { std::printf("skip: %s not loadable\n", argv[1]); return 0; }
    for (int n_par : {1, 4}) {
        for (int n_rs : {0, 3}) {
            const auto copied = run(model, n_par, n_rs, false);
            const auto inplace = run(model, n_par, n_rs, true);
            std::printf("n_par=%d n_rs_seq=%d rows=%zu gather=%016llx inplace=%016llx\n", n_par, n_rs,
                        copied.size() / llama_vocab_n_tokens(llama_model_get_vocab(model)),
                        static_cast<unsigned long long>(fnv(copied)), static_cast<unsigned long long>(fnv(inplace)));
            expect(copied.size() == inplace.size() &&
                   std::memcmp(copied.data(), inplace.data(), copied.size() * sizeof(float)) == 0, "bit-identical logits");
            run(model, n_par, n_rs, true, true);
            std::printf("  in-place GDN nodes in 3 decode steps: %d\n", inplace_nodes);
        }
    }
    llama_model_free(model);
    std::printf("recurrent in-place: all logits bit-identical\n");
    return 0;
}
