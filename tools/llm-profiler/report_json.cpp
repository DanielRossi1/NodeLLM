#include "json.hpp"
#include "report.hpp"
#include "thermal_gate.hpp"

namespace prof {

const char * const kOpTimingNote =
    "op-timing returns true on every cb_eval ask, so the scheduler evaluates and synchronises node by "
    "node: totals are inflated and backend overlap is lost. Use for relative attribution only.";

static void summary(JsonWriter & w, const std::string & k, const Summary & s) {
    w.key(k).begin_object().field("n", (unsigned long long) s.n).field("mean", s.mean)
        .field("p50", s.p50).field("p90", s.p90).field("p99", s.p99)
        .field("min", s.min).field("max", s.max).end_object();
}

static void ops(JsonWriter & w, const std::string & k, const std::vector<OpStat> & v, double total) {
    w.key(k).begin_object().field("total_ms", total).key("rows").begin_array();
    for (const auto & o : v)
        w.begin_object().field("op", o.op).field("buffer", o.buffer).field("count", (long long) o.count)
            .field("total_ms", o.total_ms).field("share", total > 0 ? o.total_ms / total : 0.0).end_object();
    w.end_array().end_object();
}

static void strings(JsonWriter & w, const std::string & k, const std::vector<std::string> & v) {
    w.key(k).begin_array();
    for (const auto & s : v) w.value(s);
    w.end_array();
}

static void phases(JsonWriter & w, const Sampler & s) {
    w.key("phases").begin_array();
    for (const auto & p : s.phases()) {
        w.begin_object().field("name", p.name).field("wall_ms", p.wall_ms).key("metrics").begin_object();
        for (const auto & m : p.metrics)
            w.key(m.first).begin_object().field("n", (unsigned long long) m.second.n)
                .field("mean", m.second.mean()).field("min", m.second.min).field("max", m.second.max)
                .field("first", m.second.first).field("last", m.second.last)
                .field("sum", m.second.sum).end_object();
        w.end_object().end_object();
    }
    w.end_array();
}

std::string to_json(const Results & r, const Sampler & s) {
    JsonWriter w;
    const Args & a = r.args;
    w.begin_object().field("tool", "llm-profiler").field("error", r.error);
    w.key("args").begin_object().field("cmdline", a.argv_line).field("model", a.model).field("ngl", a.ngl)
        .field("ctx", a.ctx).field("prompt", a.prompt).field("gen", a.gen).field("threads", a.threads)
        .field("flash_attn", a.flash_attn).field("ubatch", a.ubatch).field("batch", a.batch)
        .field("reps", a.reps).field("sample_ms", a.sample_ms).field("op_timing", a.op_timing).end_object();
    w.key("devices").begin_array();
    for (const auto & d : r.devices)
        w.begin_object().field("name", d.name).field("description", d.description).field("type", d.type)
            .field("mem_free", d.mem_free).field("mem_total", d.mem_total).end_object();
    w.end_array().field("system_info", r.system_info);
    w.key("model").begin_object().field("desc", r.model_desc).field("bytes", r.model_bytes)
        .field("params", r.model_params).end_object();
    w.key("timings").begin_object().field("backend_init_ms", r.backend_init_ms).field("model_load_ms", r.load_ms)
        .field("ctx_create_ms", r.ctx_ms).field("warmup_ms", r.warmup_ms)
        .field("load_25_ms", r.load_progress_ms[0]).field("load_50_ms", r.load_progress_ms[1])
        .field("load_75_ms", r.load_progress_ms[2]).field("load_100_ms", r.load_progress_ms[3])
        .field("rss_before_load_kb", r.rss_before_kb).field("rss_after_load_kb", r.rss_after_kb).end_object();
    w.key("context").begin_object().field("n_ctx", r.n_ctx).field("n_ubatch", r.n_ubatch)
        .field("n_threads", r.n_threads).field("state_bytes", r.state_bytes).end_object();
    w.key("memory_breakdown_bytes").begin_array();
    for (const auto & b : r.buffers)
        w.begin_object().field("buffer_type", b.buft).field("host", b.host).field("model", b.model)
            .field("context", b.context).field("compute", b.compute).end_object();
    w.end_array();
    phases(w, s);
    w.key("prefill").begin_object().field("prompt_tokens", a.prompt).key("ms").begin_array();
    for (double v : r.prefill_ms) w.value(v);
    w.end_array();
    summary(w, "tokens_per_s", summarize(r.prefill_tps));
    w.end_object();
    std::vector<double> tps;
    for (double v : r.decode_ms) tps.push_back(1e3 / v);
    w.key("decode").begin_object();
    summary(w, "latency_ms", summarize(r.decode_ms));
    summary(w, "tokens_per_s_per_token", summarize(tps));
    double sum = 0;
    for (double v : r.decode_ms) sum += v;
    w.field("tokens_per_s_overall", sum > 0 ? (double) r.decode_ms.size() / sum * 1e3 : 0.0).end_object();
    w.key("llama_perf_context").begin_object().field("t_p_eval_ms", r.perf_p_eval_ms)
        .field("t_eval_ms", r.perf_eval_ms).field("n_p_eval", r.perf_n_p_eval)
        .field("n_eval", r.perf_n_eval).field("n_reused", r.perf_n_reused).end_object();
    if (a.op_timing) {
        w.key("op_timing").begin_object().field("note", kOpTimingNote);
        ops(w, "prefill", r.ops_prefill, r.ops_prefill_total_ms);
        ops(w, "decode", r.ops_decode, r.ops_decode_total_ms);
        w.end_object();
    }
    if (a.thermal_gate) {
        auto gate = [&](const char * k, const ThermalGate & g) {
            w.key(k).begin_object().field("readable", g.readable).field("passes", gate_passes(g))
                .field("thermal_status", g.status).field("battery_c", g.battery_c).field("reason", gate_reason(g)).end_object();
        };
        w.key("thermal_gate").begin_object();
        gate("start", r.gate_start);
        gate("end", r.gate_end);
        w.field("refused", r.gate_refused).end_object();
    }
    strings(w, "thermal_zones", s.sources().thermal_zones());
    strings(w, "unavailable", s.sources().unavailable());
    strings(w, "log", r.log_lines);
    return w.end_object().str();
}

}  // namespace prof
