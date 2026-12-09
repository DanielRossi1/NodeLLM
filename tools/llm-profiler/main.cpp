// llm-profiler: measures phases, memory, CPU, thermal and energy of one llama.cpp inference run.
#include <cstdio>
#include <fstream>

#include "args.hpp"
#include "llama_log.hpp"
#include "report.hpp"
#include "sampler.hpp"
#include "session.hpp"
#include "thermal_gate.hpp"

namespace {

constexpr int kExitGateRefused = 4;  // thermal gate failed before or after the measured reps

// Reads the thermal gate into `gate`; under --thermal-gate=required a failed reading or a failed check refuses the run.
bool gate_refuses(prof::Results & res, prof::ThermalGate & gate, const char * when) {
    if (!res.args.thermal_gate) return false;
    gate = prof::read_thermal_gate();
    if (prof::gate_passes(gate)) return false;
    res.gate_refused = true;
    res.error = std::string("thermal gate refused the run (") + when + "): " + prof::gate_reason(gate);
    return true;
}

}  // namespace

int main(int argc, char ** argv) {
    prof::Results res;
    std::string err = prof::parse_args(argc, argv, res.args);
    if (!err.empty()) { std::fputs(err.c_str(), stderr); return err.rfind("usage", 0) == 0 ? 0 : 2; }

    prof::install_log_capture(&res, res.args.verbose);
    prof::Sampler sampler(res.args.sample_ms);
    sampler.start();
    {
        prof::Session s(res, sampler);
        // The gate runs before loading (a hot phone must not take a 1 GB load) and again before the measured shape.
        bool ok = !gate_refuses(res, res.gate_start, "before load") && s.init_backends() && s.load_model() && s.create_context();
        if (ok) ok = !gate_refuses(res, res.gate_start, "before measurement");
        ok = ok && prof::run_warmup(s);
        if (ok) s.capture_memory();  // compute buffers exist only after the first graph ran
        ok = ok && prof::run_measured(s);
        (void) ok;
        if (res.args.thermal_gate && res.error.empty()) gate_refuses(res, res.gate_end, "after the run");
    }
    sampler.set_phase("");
    sampler.stop();

    std::fputs(prof::to_text(res, sampler).c_str(), stdout);
    if (!res.args.out_json.empty()) {
        std::ofstream f(res.args.out_json, std::ios::binary);
        f << prof::to_json(res, sampler) << "\n";
        if (!f) { std::fprintf(stderr, "cannot write %s\n", res.args.out_json.c_str()); return 3; }
    }
    if (res.gate_refused) return kExitGateRefused;
    return res.error.empty() ? 0 : 1;
}
