// One-shot collection of all process/system metrics a sampler tick records.
#pragma once
#include <cmath>
#include <set>
#include <string>
#include <utility>
#include <vector>

namespace prof {

using Sample = std::pair<std::string, double>;

class Sources {
public:
    Sources();
    // Appends this tick's metrics. dt_s = seconds since the previous tick (0 on the first).
    void collect(double dt_s, std::vector<Sample> & out);
    // Metrics that were never readable (filled progressively; query after the run).
    std::vector<std::string> unavailable() const;
    std::vector<std::string> thermal_zones() const { return zone_names_; }

private:
    void collect_memory(std::vector<Sample> & out);
    void collect_cpu(double dt_s, std::vector<Sample> & out);
    void collect_freq(std::vector<Sample> & out);
    void collect_thermal(std::vector<Sample> & out);
    void collect_battery(double dt_s, std::vector<Sample> & out);
    void collect_gpu(std::vector<Sample> & out);
    void discover_gpu();
    void note(const std::string & name, bool ok) { (ok ? seen_ : missing_).insert(name); }

    std::vector<std::string> zone_paths_, zone_names_, policy_paths_;
    std::set<std::string> missing_, seen_;
    long long prev_ticks_ = -1;
    double tick_hz_;
    std::string devfreq_path_;               // /sys/class/devfreq/*kgsl* when listable
    bool have_busy_ = false;
    unsigned long long busy_prev_ = 0, total_prev_ = 0;
};

// Pure KGSL helpers (host-tested in selftest.cpp).
bool parse_gpubusy(const std::string & text, unsigned long long & busy, unsigned long long & total);
double gpu_busy_percent(unsigned long long prev_busy, unsigned long long prev_total, unsigned long long busy,
                        unsigned long long total);

}  // namespace prof
