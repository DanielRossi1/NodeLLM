// Warm-up and measured repetitions. Each repetition clears the KV cache and recurrent state, prefills the prompt
// and decodes at that same depth, so prefill and decode are timed on identical state.
#include <algorithm>
#include <random>
#include <vector>

#include "llama.h"
#include "session.hpp"
#include "sysfs.hpp"

namespace prof {

namespace {

double ms_since(long long t0) { return (double) (monotonic_ns() - t0) / 1e6; }

std::vector<llama_token> random_tokens(const Session & s, int n) {
    int nv = llama_vocab_n_tokens(llama_model_get_vocab(s.model));
    std::mt19937 rng(1234);  // fixed seed: reproducible prompts
    std::uniform_int_distribution<int> d(0, nv - 1);
    std::vector<llama_token> t((size_t) n);
    for (auto & x : t) x = d(rng);
    return t;
}

// Decodes tokens in chunks of at most n_batch; synchronises so timings include device work.
bool decode_chunks(Session & s, std::vector<llama_token> & t) {
    const int nb = (int) s.res.args.batch;
    for (int off = 0; off < (int) t.size(); off += nb) {
        int n = std::min(nb, (int) t.size() - off);
        if (s.res.args.op_timing) s.ops.begin_decode();
        if (llama_decode(s.ctx, llama_batch_get_one(t.data() + off, n)) != 0) {
            s.res.error = "llama_decode failed";
            return false;
        }
    }
    llama_synchronize(s.ctx);
    return true;
}

// Clears KV cache and recurrent state (data = true), so every repetition starts from the same empty state.
void clear_state(Session & s) { llama_memory_clear(llama_get_memory(s.ctx), true); }

struct RepTiming {
    double prefill_ms = 0;
    std::vector<double> decode_ms;  // one entry per generated token
};

// One repetition: prefill `prompt`, then decode `gen` tokens at depth prompt.size(). With `measured` the sampler
// phases are opened; per-op tables (op timing) are taken only when `keep_ops` is set.
bool run_rep(Session & s, std::vector<llama_token> & prompt, std::vector<llama_token> & tok, RepTiming & out,
             bool measured, bool keep_ops) {
    const bool ops = keep_ops && s.res.args.op_timing;
    clear_state(s);
    if (ops) s.ops.reset();
    if (measured) s.sampler.set_phase("prefill");
    long long t0 = monotonic_ns();
    if (!decode_chunks(s, prompt)) return false;
    out.prefill_ms = ms_since(t0);
    if (ops) {
        s.res.ops_prefill = s.ops.sorted();
        s.res.ops_prefill_total_ms = s.ops.total_ms();
        s.ops.reset();
    }
    if (measured) s.sampler.set_phase("decode");
    for (int i = 0; i < s.res.args.gen; ++i) {
        t0 = monotonic_ns();
        if (!decode_chunks(s, tok)) return false;
        out.decode_ms.push_back(ms_since(t0));
    }
    if (ops) {
        s.res.ops_decode = s.ops.sorted();
        s.res.ops_decode_total_ms = s.ops.total_ms();
    }
    return true;
}

}  // namespace

// Full-length warm-up at the measured shape (prompt + gen tokens); not recorded.
bool run_warmup(Session & s) {
    s.sampler.set_phase("warmup");
    auto prompt = random_tokens(s, s.res.args.prompt);
    auto tok = random_tokens(s, 1);
    RepTiming warm;
    long long t0 = monotonic_ns();
    bool ok = run_rep(s, prompt, tok, warm, false, false);
    s.res.warmup_ms = ms_since(t0);
    clear_state(s);
    llama_perf_context_reset(s.ctx);  // perf cross-check covers the measured reps only
    s.ops.reset();
    return ok;
}

bool run_measured(Session & s) {
    auto prompt = random_tokens(s, s.res.args.prompt);
    auto tok = random_tokens(s, 1);  // fixed token: per-token cost must not include sampling
    for (int r = 0; r < s.res.args.reps; ++r) {
        RepTiming t;
        if (!run_rep(s, prompt, tok, t, true, r == s.res.args.reps - 1)) return false;
        s.res.prefill_ms.push_back(t.prefill_ms);
        s.res.prefill_tps.push_back((double) prompt.size() / t.prefill_ms * 1e3);
        s.res.decode_ms.insert(s.res.decode_ms.end(), t.decode_ms.begin(), t.decode_ms.end());
    }
    llama_perf_context_data p = llama_perf_context(s.ctx);
    s.res.perf_p_eval_ms = p.t_p_eval_ms;
    s.res.perf_eval_ms = p.t_eval_ms;
    s.res.perf_n_p_eval = p.n_p_eval;
    s.res.perf_n_eval = p.n_eval;
    s.res.perf_n_reused = p.n_reused;
    return true;
}

}  // namespace prof
