// Warmup, prefill and decode phases.
#include <algorithm>
#include <random>
#include <vector>

#include "llama.h"
#include "session.hpp"
#include "sysfs.hpp"

namespace prof {

static double ms_since(long long t0) { return (double) (monotonic_ns() - t0) / 1e6; }

static std::vector<llama_token> random_tokens(const Session & s, int n) {
    int nv = llama_vocab_n_tokens(llama_model_get_vocab(s.model));
    std::mt19937 rng(1234);  // fixed seed: reproducible prompts
    std::uniform_int_distribution<int> d(0, nv - 1);
    std::vector<llama_token> t((size_t) n);
    for (auto & x : t) x = d(rng);
    return t;
}

// Decodes tokens in chunks of at most n_batch; synchronises so timings include device work.
static bool decode_chunks(Session & s, std::vector<llama_token> & t) {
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

static void clear_memory(Session & s) { llama_memory_clear(llama_get_memory(s.ctx), true); }

bool run_warmup(Session & s) {
    s.sampler.set_phase("warmup");
    auto t = random_tokens(s, std::min(s.res.args.prompt, 16));
    long long t0 = monotonic_ns();
    bool ok = decode_chunks(s, t);
    s.res.warmup_ms = ms_since(t0);
    clear_memory(s);
    llama_perf_context_reset(s.ctx);  // perf cross-check covers prefill+decode only
    s.ops.reset();
    return ok;
}

bool run_prefill(Session & s) {
    s.sampler.set_phase("prefill");
    auto t = random_tokens(s, s.res.args.prompt);
    for (int r = 0; r < s.res.args.reps; ++r) {
        clear_memory(s);  // every rep starts from an empty KV cache; the last one stays for decode
        long long t0 = monotonic_ns();
        if (!decode_chunks(s, t)) return false;
        double ms = ms_since(t0);
        s.res.prefill_ms.push_back(ms);
        s.res.prefill_tps.push_back((double) t.size() / ms * 1e3);
    }
    s.res.ops_prefill = s.ops.sorted();
    s.res.ops_prefill_total_ms = s.ops.total_ms();
    s.ops.reset();
    return true;
}

bool run_decode(Session & s) {
    s.sampler.set_phase("decode");
    // Fixed token: per-token cost must not include sampling. Cache depth = prompt length.
    std::vector<llama_token> tok = random_tokens(s, 1);
    for (int i = 0; i < s.res.args.gen; ++i) {
        long long t0 = monotonic_ns();
        if (!decode_chunks(s, tok)) return false;
        s.res.decode_ms.push_back(ms_since(t0));
    }
    s.res.ops_decode = s.ops.sorted();
    s.res.ops_decode_total_ms = s.ops.total_ms();
    llama_perf_context_data p = llama_perf_context(s.ctx);
    s.res.perf_p_eval_ms = p.t_p_eval_ms;
    s.res.perf_eval_ms = p.t_eval_ms;
    s.res.perf_n_p_eval = p.n_p_eval;
    s.res.perf_n_eval = p.n_eval;
    s.res.perf_n_reused = p.n_reused;
    return true;
}

}  // namespace prof
