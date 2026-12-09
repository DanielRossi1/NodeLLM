// Command-line arguments of llm-profiler.
#pragma once
#include <string>

namespace prof {

struct Args {
    std::string model, out_json;
    int ngl = 99;          // layers offloaded to GPU backends
    int ctx = 0;           // 0 = prompt + gen + 32
    int prompt = 512;      // -p prompt tokens
    int gen = 128;         // -n generated tokens
    int threads = 4;       // -t
    int flash_attn = 0;    // -fa 0/1
    int ubatch = 512;      // -ub
    int batch = 2048;      // -b
    int reps = 3;          // -r prefill repetitions
    int sample_ms = 50;    // --sample-ms
    int outputs_max = 0;   // --n-outputs-max (0 = llama default: n_batch)
    bool op_timing = false;
    bool verbose = false;  // --verbose: pass llama/ggml log through to stderr
    bool thermal_gate = false;  // --thermal-gate=required: refuse to measure unless status <= 1 and battery <= 32.5 C
    std::string argv_line; // reconstructed command line (for the report)
};

// Returns "" on success, otherwise an error / usage message (also for -h).
std::string parse_args(int argc, char ** argv, Args & a);

}  // namespace prof
