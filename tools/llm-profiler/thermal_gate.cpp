#include "thermal_gate.hpp"

#include <cmath>
#include <cstdio>
#include <cstdlib>

namespace prof {

namespace {

// Returns the integer right after `key` on the same line, if any.
bool number_after(const std::string & text, const char * key, long long & out) {
    size_t at = text.find(key);
    if (at == std::string::npos) return false;
    at += std::char_traits<char>::length(key);
    char * end = nullptr;
    out = std::strtoll(text.c_str() + at, &end, 10);
    return end != text.c_str() + at;
}

bool run_capture(const char * command, std::string & out) {
    FILE * pipe = popen(command, "r");
    if (!pipe) return false;
    char buf[512];
    size_t n;
    while ((n = std::fread(buf, 1, sizeof buf, pipe)) > 0) out.append(buf, n);
    return pclose(pipe) == 0;
}

}  // namespace

bool parse_thermal_status(const std::string & text, int & status) {
    long long v;
    if (!number_after(text, "Thermal Status:", v) || v < 0 || v > 6) return false;
    status = (int) v;
    return true;
}

bool parse_battery_temp_c(const std::string & text, double & celsius) {
    long long tenths;
    if (!number_after(text, "temperature:", tenths) || tenths < -400 || tenths > 1000) return false;
    celsius = (double) tenths / 10.0;
    return true;
}

bool gate_passes(const ThermalGate & gate) {
    return gate.readable && gate.status >= 0 && gate.status <= kGateMaxThermalStatus && gate.battery_c <= kGateBatteryLimitC;
}

std::string gate_reason(const ThermalGate & gate) {
    if (!gate.readable) return gate.error.empty() ? "thermal gate not read" : gate.error;
    char buf[160];
    std::snprintf(buf, sizeof buf, "thermal status %d (limit %d), battery %.1f C (limit %.1f)", gate.status,
                  kGateMaxThermalStatus, gate.battery_c, kGateBatteryLimitC);
    return buf;
}

ThermalGate read_thermal_gate() {
    ThermalGate gate;
    std::string thermal, battery;
    if (!run_capture("dumpsys thermalservice 2>/dev/null", thermal) || !parse_thermal_status(thermal, gate.status)) {
        gate.error = "thermal status unreadable (dumpsys thermalservice)";
        return gate;
    }
    if (!run_capture("dumpsys battery 2>/dev/null", battery) || !parse_battery_temp_c(battery, gate.battery_c)) {
        gate.error = "battery temperature unreadable (dumpsys battery)";
        return gate;
    }
    gate.readable = true;
    return gate;
}

}  // namespace prof
