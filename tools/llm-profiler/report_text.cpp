#include <cmath>
#include <cstdio>
#include <string>

#include "report.hpp"
#include "thermal_gate.hpp"

namespace prof {

namespace {

std::string fmt(const char * f, double a = 0, double b = 0) {
    char buf[256];
    std::snprintf(buf, sizeof buf, f, a, b);
    return buf;
}

const Agg * find(const PhaseRecord & p, const std::string & k) {
    auto it = p.metrics.find(k);
    return it == p.metrics.end() || it->second.n == 0 ? nullptr : &it->second;
}

double max_prefix(const PhaseRecord & p, const std::string & prefix) {
    double m = NAN;
    for (const auto & kv : p.metrics)
        if (kv.first.compare(0, prefix.size(), prefix) == 0 && (std::isnan(m) || kv.second.max > m)) m = kv.second.max;
    return m;
}

std::string cell(double v, const char * f) { return std::isnan(v) ? "n/a" : fmt(f, v); }

std::string gate_line(const ThermalGate & g) { return std::string(gate_passes(g) ? "PASS " : "FAIL ") + gate_reason(g); }

void phase_table(std::string & o, const Sampler & s) {
    o += "\nPhases (sampler aggregates; n/a = metric unreadable or no sample landed in the phase)\n";
    char line[256];
    std::snprintf(line, sizeof line, "%-13s %10s %9s %9s %9s %7s %6s %8s %8s %8s %7s\n", "phase", "wall_ms", "rss_mean", "rss_max",
                  "pss_max", "cpu%", "gpu%", "pwr_W", "energy_J", "maxTemp", "majflt");
    o += line;
    for (const auto & p : s.phases()) {
        const Agg *rss = find(p, "VmRSS_kb"), *pss = find(p, "Pss_kb"), *cpu = find(p, "cpu_pct_of_one_core"),
                  *gpu = find(p, "gpu_busy_pct"), *pw = find(p, "batt_power_w"), *en = find(p, "energy_j"),
                  *mf = find(p, "majflt");
        double t = max_prefix(p, "temp_c.");
        std::snprintf(line, sizeof line, "%-13s %10.1f %9s %9s %9s %7s %6s %8s %8s %8s %7s\n", p.name.c_str(), p.wall_ms,
                      cell(rss ? rss->mean() / 1024 : NAN, "%.0fMB").c_str(), cell(rss ? rss->max / 1024 : NAN, "%.0fMB").c_str(),
                      cell(pss ? pss->max / 1024 : NAN, "%.0fMB").c_str(), cell(cpu ? cpu->mean() : NAN, "%.0f").c_str(),
                      cell(gpu ? gpu->mean() : NAN, "%.0f").c_str(),
                      cell(pw ? pw->mean() : NAN, "%.2f").c_str(), cell(en ? en->sum : NAN, "%.2f").c_str(),
                      cell(t, "%.1fC").c_str(), cell(mf ? mf->last - mf->first : NAN, "%.0f").c_str());
        o += line;
    }
}

void ops_table(std::string & o, const char * title, const std::vector<OpStat> & v, double total) {
    o += std::string("\nTop ops (") + title + ", total " + fmt("%.1f", total) + " ms)\n";
    char line[256];
    for (size_t i = 0; i < v.size() && i < 25; ++i) {
        std::snprintf(line, sizeof line, "  %-22s %-24s n=%-7lld %10.2f ms %5.1f%%\n", v[i].op.c_str(), v[i].buffer.c_str(),
                      v[i].count, v[i].total_ms, total > 0 ? 100.0 * v[i].total_ms / total : 0.0);
        o += line;
    }
}

}  // namespace

std::string to_text(const Results & r, const Sampler & s) {
    std::string o = "== llm-profiler ==\n";
    if (!r.error.empty()) o += "ERROR: " + r.error + "\n";
    o += "devices:\n";
    for (const auto & d : r.devices)
        o += "  " + d.type + " " + d.name + " (" + d.description + ") free/total MiB " +
             std::to_string(d.mem_free >> 20) + "/" + std::to_string(d.mem_total >> 20) + "\n";
    o += "model: " + r.model_desc + ", " + std::to_string(r.model_bytes >> 20) + " MiB\n";
    o += fmt("backend_init %.1f ms, model_load %.1f ms", r.backend_init_ms, r.load_ms);
    o += fmt(" (25/50/75/100%%: %.0f", r.load_progress_ms[0]) + fmt("/%.0f", r.load_progress_ms[1]) +
         fmt("/%.0f", r.load_progress_ms[2]) + fmt("/%.0f ms)", r.load_progress_ms[3]) + "\n";
    o += "RSS before/after load: " + format_mib(r.rss_before_kb) + " / " + format_mib(r.rss_after_kb) + " MiB\n";
    if (r.args.thermal_gate) o += "thermal gate start: " + gate_line(r.gate_start) + "\n";
    o += fmt("ctx_create %.1f ms, warmup %.1f ms", r.ctx_ms, r.warmup_ms) + ", n_ctx " + std::to_string(r.n_ctx) +
         ", state " + std::to_string(r.state_bytes >> 20) + " MiB\n";
    o += "memory breakdown (MiB: model/context/compute):\n";
    for (const auto & b : r.buffers)
        o += "  " + b.buft + (b.host ? " [host] " : " ") + std::to_string(b.model >> 20) + "/" + std::to_string(b.context >> 20) +
             "/" + std::to_string(b.compute >> 20) + "\n";
    phase_table(o, s);
    Summary pf = summarize(r.prefill_tps), dl = summarize(r.decode_ms);
    o += fmt("\nprefill %.0f tok", r.args.prompt) + fmt(": tok/s mean %.1f p50 %.1f", pf.mean, pf.p50) +
         fmt(" p90 %.1f p99 %.1f", pf.p90, pf.p99) + " over " + std::to_string(pf.n) + " reps\n";
    o += fmt("decode latency ms: mean %.2f p50 %.2f", dl.mean, dl.p50) + fmt(" p90 %.2f p99 %.2f", dl.p90, dl.p99) +
         fmt(" min %.2f max %.2f", dl.min, dl.max) + fmt(" -> %.2f tok/s (1000/p50)", 1e3 / dl.p50) + "\n";
    if (r.args.thermal_gate) o += "thermal gate end: " + gate_line(r.gate_end) + "\n";
    o += fmt("llama_perf: prompt eval %.1f ms", r.perf_p_eval_ms) + " / " + std::to_string(r.perf_n_p_eval) +
         fmt(" tok, eval %.1f ms", r.perf_eval_ms) + " / " + std::to_string(r.perf_n_eval) + " tok\n";
    if (r.args.op_timing) {
        o += std::string("\nNOTE: ") + kOpTimingNote + "\n";
        ops_table(o, "prefill", r.ops_prefill, r.ops_prefill_total_ms);
        ops_table(o, "decode", r.ops_decode, r.ops_decode_total_ms);
    }
    o += "\nunavailable metrics:";
    auto un = s.sources().unavailable();
    if (un.empty()) o += " none";
    for (const auto & u : un) o += "\n  - " + u;
    return o + "\n";
}

}  // namespace prof
