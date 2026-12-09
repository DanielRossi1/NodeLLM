#include "sources.hpp"

#include <dirent.h>
#include <unistd.h>

#include <algorithm>
#include <cstdlib>

#include "sysfs.hpp"

namespace prof {

static std::vector<std::string> list_dir(const std::string & dir, const std::string & prefix) {
    std::vector<std::string> r;
    if (DIR * d = opendir(dir.c_str())) {
        while (dirent * e = readdir(d)) {
            std::string n = e->d_name;
            if (n.compare(0, prefix.size(), prefix) == 0) r.push_back(dir + "/" + n);
        }
        closedir(d);
    }
    std::sort(r.begin(), r.end());
    return r;
}

Sources::Sources() : tick_hz_((double) sysconf(_SC_CLK_TCK)) {
    const std::string tz = "/sys/class/thermal";
    for (const auto & z : list_dir(tz, "thermal_zone")) {
        long long t;
        if (zone_paths_.size() >= 12 || !read_ll(z + "/temp", t)) continue;
        std::string type;
        read_text(z + "/type", type);
        while (!type.empty() && (type.back() == '\n' || type.back() == '\r')) type.pop_back();
        zone_paths_.push_back(z + "/temp");
        zone_names_.push_back(z.substr(z.rfind('/') + 1) + ":" + type);
    }
    policy_paths_ = list_dir("/sys/devices/system/cpu/cpufreq", "policy");
    discover_gpu();
}

std::vector<std::string> Sources::unavailable() const {
    std::vector<std::string> r;
    for (const auto & m : missing_) if (!seen_.count(m)) r.push_back(m);
    if (zone_paths_.empty()) r.push_back("thermal_zones (none readable)");
    if (policy_paths_.empty()) r.push_back("cpufreq_policies (none found)");
    return r;
}

void Sources::collect(double dt_s, std::vector<Sample> & out) {
    collect_memory(out);
    collect_cpu(dt_s, out);
    collect_freq(out);
    collect_thermal(out);
    collect_battery(dt_s, out);
    collect_gpu(out);
}

void Sources::collect_memory(std::vector<Sample> & out) {
    static const char * st[] = {"VmRSS", "VmHWM", "VmSwap"};
    for (const char * k : st) {
        long long v;
        bool ok = read_key_kb("/proc/self/status", k, v);
        note(k, ok);
        if (ok) out.push_back({std::string(k) + "_kb", (double) v});
    }
    static const char * sm[] = {"Pss", "Pss_Anon", "Pss_File", "Pss_Shmem"};
    for (const char * k : sm) {
        long long v;
        bool ok = read_key_kb("/proc/self/smaps_rollup", k, v);
        note(std::string("smaps_rollup.") + k, ok);
        if (ok) out.push_back({std::string(k) + "_kb", (double) v});
    }
    long long rb;
    bool ok = read_key_kb("/proc/self/io", "read_bytes", rb);
    note("proc_io.read_bytes", ok);
    if (ok) out.push_back({"io_read_bytes", (double) rb});
}

void Sources::collect_cpu(double dt_s, std::vector<Sample> & out) {
    std::string s;
    bool ok = read_text("/proc/self/stat", s);
    note("proc_stat", ok);
    size_t rp = ok ? s.rfind(')') : std::string::npos;
    if (rp == std::string::npos) return;
    // Fields after ")": state(3) ppid ... minflt(10) cminflt majflt(12) cmajflt utime(14) stime(15)
    std::vector<long long> f;
    const char * p = s.c_str() + rp + 2;
    while (*p) {
        while (*p == ' ') ++p;
        if (!*p) break;
        if (*p >= '0' && *p <= '9') f.push_back(std::strtoll(p, nullptr, 10));
        else f.push_back(0);
        while (*p && *p != ' ') ++p;
    }
    if (f.size() < 13) return;  // f[0] is field 3; utime is field 14 -> f[11]
    out.push_back({"minflt", (double) f[7]});
    out.push_back({"majflt", (double) f[9]});
    long long ticks = f[11] + f[12];
    if (prev_ticks_ >= 0 && dt_s > 0)
        out.push_back({"cpu_pct_of_one_core", 100.0 * (double) (ticks - prev_ticks_) / tick_hz_ / dt_s});
    prev_ticks_ = ticks;
}

}  // namespace prof
