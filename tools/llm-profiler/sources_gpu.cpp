// Adreno/KGSL probes: GPU busy % from gpubusy deltas, GPU clock and per-process GPU memory when readable.
// On the SM-A528B, shell-uid reads of kgsl gpuclk and devfreq are denied and debugfs is absent; every
// probe that fails is listed under "unavailable" instead of being guessed.
#include <dirent.h>

#include <cmath>
#include <cstdlib>
#include <string>
#include <unistd.h>

#include "sources.hpp"
#include "sysfs.hpp"

namespace prof {

namespace {
const char * const kKgsl = "/sys/class/kgsl/kgsl-3d0";
}  // namespace

// gpubusy holds two counters: busy and total cycles since boot (same unit).
bool parse_gpubusy(const std::string & text, unsigned long long & busy, unsigned long long & total) {
    char * end = nullptr;
    busy = std::strtoull(text.c_str(), &end, 10);
    if (end == text.c_str()) return false;
    char * next = nullptr;
    total = std::strtoull(end, &next, 10);
    return next != end && total > 0;
}

double gpu_busy_percent(unsigned long long prev_busy, unsigned long long prev_total, unsigned long long busy,
                        unsigned long long total) {
    if (total <= prev_total || busy < prev_busy) return NAN;  // counters did not advance (or reset)
    return 100.0 * (double) (busy - prev_busy) / (double) (total - prev_total);
}

void Sources::discover_gpu() {
    // Listing /sys/class/devfreq is denied on the target; the probe then reports devfreq as unavailable.
    if (DIR * d = opendir("/sys/class/devfreq")) {
        while (dirent * e = readdir(d)) {
            std::string n = e->d_name;
            if (n.find("kgsl") != std::string::npos) devfreq_path_ = "/sys/class/devfreq/" + n;
        }
        closedir(d);
    }
}

void Sources::collect_gpu(std::vector<Sample> & out) {
    std::string text;
    unsigned long long busy = 0, total = 0;
    bool parsed = read_text(std::string(kKgsl) + "/gpubusy", text) && parse_gpubusy(text, busy, total);
    note("kgsl.gpubusy", parsed);
    if (parsed) {
        if (have_busy_) {
            double pct = gpu_busy_percent(busy_prev_, total_prev_, busy, total);
            if (!std::isnan(pct)) out.push_back({"gpu_busy_pct", pct});
        }
        busy_prev_ = busy;
        total_prev_ = total;
        have_busy_ = true;
    }
    long long hz = 0;
    bool clock = read_ll(std::string(kKgsl) + "/gpuclk", hz);
    note("kgsl.gpuclk", clock);
    if (clock) out.push_back({"gpu_freq_mhz", (double) hz / 1e6});
    bool devfreq = !devfreq_path_.empty() && read_ll(devfreq_path_ + "/cur_freq", hz);
    note("devfreq.kgsl.cur_freq", devfreq);
    if (devfreq && !clock) out.push_back({"gpu_freq_mhz", (double) hz / 1e6});
    // Per-process GPU memory: the only candidate is KGSL debugfs (root-only on Android); unverified path.
    long long gpu_mem_kb = 0;
    bool mem = read_key_kb("/sys/kernel/debug/kgsl/proc/" + std::to_string(getpid()) + "/mem", "gpu_mem", gpu_mem_kb);
    note("kgsl.debugfs.proc_mem (root-only, path unverified)", mem);
    if (mem) out.push_back({"gpu_mem_kb", (double) gpu_mem_kb});
}

}  // namespace prof
