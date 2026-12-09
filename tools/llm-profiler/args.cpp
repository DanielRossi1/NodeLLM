#include "args.hpp"

#include <cstdlib>
#include <cstring>

namespace prof {

static const char * kUsage =
    "usage: llm-profiler -m model.gguf [-ngl N] [-c ctx] [-p N] [-n N] [-t N] [-fa 0|1]\n"
    "                    [-ub N] [-b N] [-r N] [--op-timing] [--sample-ms N] [--n-outputs-max N] [--verbose]\n"
    "                    [--thermal-gate=off|required] [-o out.json]\n";

std::string parse_args(int argc, char ** argv, Args & a) {
    for (int i = 0; i < argc; ++i) { a.argv_line += argv[i]; a.argv_line += ' '; }
    for (int i = 1; i < argc; ++i) {
        std::string k = argv[i];
        auto need = [&](const char *& v) { if (i + 1 >= argc) return false; v = argv[++i]; return true; };
        const char * v = nullptr;
        auto num = [&](int & dst) {
            if (!need(v)) return false;
            char * end = nullptr;
            long x = std::strtol(v, &end, 10);
            if (end == v || *end) return false;
            dst = (int) x;
            return true;
        };
        bool ok = true;
        if (k == "-h" || k == "--help") return kUsage;
        else if (k == "-m") { ok = need(v); if (ok) a.model = v; }
        else if (k == "-o") { ok = need(v); if (ok) a.out_json = v; }
        else if (k == "-ngl") ok = num(a.ngl);
        else if (k == "-c") ok = num(a.ctx);
        else if (k == "-p") ok = num(a.prompt);
        else if (k == "-n") ok = num(a.gen);
        else if (k == "-t") ok = num(a.threads);
        else if (k == "-fa") ok = num(a.flash_attn);
        else if (k == "-ub") ok = num(a.ubatch);
        else if (k == "-b") ok = num(a.batch);
        else if (k == "-r") ok = num(a.reps);
        else if (k == "--sample-ms") ok = num(a.sample_ms);
        else if (k == "--n-outputs-max") ok = num(a.outputs_max);
        else if (k == "--op-timing") a.op_timing = true;
        else if (k == "--verbose") a.verbose = true;
        else if (k == "--thermal-gate=required") a.thermal_gate = true;
        else if (k == "--thermal-gate=off") a.thermal_gate = false;
        else return "unknown argument: " + k + "\n" + kUsage;
        if (!ok) return "bad or missing value for " + k + "\n" + kUsage;
    }
    if (a.model.empty()) return std::string("missing -m model.gguf\n") + kUsage;
    if (a.prompt < 1 || a.gen < 0 || a.reps < 1 || a.threads < 1 || a.batch < 1 || a.ubatch < 1)
        return std::string("-p/-r/-t/-b/-ub must be >= 1 and -n >= 0\n") + kUsage;
    return "";
}

}  // namespace prof
