// Hardware sensors: cpufreq, thermal zones, battery current/voltage.
#include <cmath>

#include "sources.hpp"
#include "sysfs.hpp"

namespace prof {

void Sources::collect_freq(std::vector<Sample> & out) {
    for (const auto & p : policy_paths_) {
        long long khz;
        bool ok = read_ll(p + "/scaling_cur_freq", khz);
        note("cpufreq.scaling_cur_freq", ok);
        if (ok) out.push_back({"freq_mhz." + p.substr(p.rfind('/') + 1), (double) khz / 1000.0});
    }
}

void Sources::collect_thermal(std::vector<Sample> & out) {
    for (size_t i = 0; i < zone_paths_.size(); ++i) {
        long long mc;
        bool ok = read_ll(zone_paths_[i], mc);
        note("thermal." + zone_names_[i], ok);
        if (ok) out.push_back({"temp_c." + zone_names_[i], (double) mc / 1000.0});
    }
}

// Units assumed uA / uV (typical for Android power_supply); sign convention is device-specific
// and unverified, so power and energy use |I| * V and the raw signed current is kept too.
void Sources::collect_battery(double dt_s, std::vector<Sample> & out) {
    const std::string b = "/sys/class/power_supply/battery/";
    long long ua = 0, uv = 0;
    bool oi = read_ll(b + "current_now", ua), ov = read_ll(b + "voltage_now", uv);
    note("battery.current_now", oi);
    note("battery.voltage_now", ov);
    if (oi) out.push_back({"batt_current_ua", (double) ua});
    if (ov) out.push_back({"batt_voltage_uv", (double) uv});
    if (!oi || !ov) return;
    double w = std::fabs((double) ua) * (double) uv / 1e12;
    out.push_back({"batt_power_w", w});
    if (dt_s > 0) out.push_back({"energy_j", w * dt_s});
}

}  // namespace prof
