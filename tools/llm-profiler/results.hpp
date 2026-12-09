// Plain data collected during a run; consumed by report.cpp.
#pragma once
#include <string>
#include <vector>

#include "args.hpp"
#include "op_timing.hpp"
#include "stats.hpp"
#include "thermal_gate.hpp"

namespace prof {

struct DeviceInfo {
    std::string name, description, type;
    unsigned long long mem_free = 0, mem_total = 0;
};

struct BufferMem {  // from llama_get_memory_breakdown (llama-ext.h, unstable staging API)
    std::string buft;
    bool host = false;
    unsigned long long model = 0, context = 0, compute = 0;
};

struct Results {
    Args args;
    std::string system_info, model_desc, error;
    std::vector<DeviceInfo> devices;
    double backend_init_ms = 0, load_ms = 0, ctx_ms = 0, warmup_ms = 0;
    ThermalGate gate_start, gate_end;  // thermal gate readings before and after the measured reps
    bool gate_refused = false;         // --thermal-gate=required and the gate did not pass before measuring
    double load_progress_ms[4] = {-1, -1, -1, -1};  // time to 25/50/75/100 %
    long long rss_before_kb = -1, rss_after_kb = -1;
    unsigned long long model_bytes = 0, model_params = 0, state_bytes = 0;
    int n_ctx = 0, n_ubatch = 0, n_threads = 0;
    std::vector<BufferMem> buffers;
    std::vector<double> prefill_ms, prefill_tps;  // one entry per measured rep
    std::vector<double> decode_ms;                 // per-token latency, pooled over reps (each at the prompt depth)
    double perf_p_eval_ms = 0, perf_eval_ms = 0;
    int perf_n_p_eval = 0, perf_n_eval = 0, perf_n_reused = 0;
    std::vector<OpStat> ops_prefill, ops_decode;
    double ops_prefill_total_ms = 0, ops_decode_total_ms = 0;
    std::vector<std::string> log_lines;
};

}  // namespace prof
