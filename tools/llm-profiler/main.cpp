// llm-profiler: measures phases, memory, CPU, thermal and energy of one llama.cpp inference run.
#include <cstdio>
#include <fstream>

#include "args.hpp"
#include "llama_log.hpp"
#include "report.hpp"
#include "sampler.hpp"
#include "session.hpp"

int main(int argc, char ** argv) {
    prof::Results res;
    std::string err = prof::parse_args(argc, argv, res.args);
    if (!err.empty()) { std::fputs(err.c_str(), stderr); return err.rfind("usage", 0) == 0 ? 0 : 2; }

    prof::install_log_capture(&res, res.args.verbose);
    prof::Sampler sampler(res.args.sample_ms);
    sampler.start();
    {
        prof::Session s(res, sampler);
        bool ok = s.init_backends() && s.load_model() && s.create_context() && prof::run_warmup(s);
        if (ok) s.capture_memory();  // compute buffers exist only after the first graph ran
        ok = ok && prof::run_prefill(s) && prof::run_decode(s);
        (void) ok;
    }
    sampler.set_phase("");
    sampler.stop();

    std::fputs(prof::to_text(res, sampler).c_str(), stdout);
    if (!res.args.out_json.empty()) {
        std::ofstream f(res.args.out_json, std::ios::binary);
        f << prof::to_json(res, sampler) << "\n";
        if (!f) { std::fprintf(stderr, "cannot write %s\n", res.args.out_json.c_str()); return 3; }
    }
    return res.error.empty() ? 0 : 1;
}
