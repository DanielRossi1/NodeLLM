// Thermal gate for measured runs: Android thermal status and battery temperature, read via dumpsys
// (readable by the shell user without root; /sys/class/power_supply is not).
#pragma once
#include <cmath>
#include <string>

namespace prof {

constexpr double kGateBatteryLimitC = 32.5;  // battery must be at or below this before and after a run
constexpr int kGateMaxThermalStatus = 1;     // Android thermal status 0 (none) or 1 (light)

struct ThermalGate {
    bool readable = false;  // both values parsed
    int status = -1;        // Android thermal status (0 none .. 6 shutdown)
    double battery_c = NAN; // battery temperature, degrees Celsius
    std::string error;      // why readable is false
};

// Pure parsers over dumpsys text (host-tested in selftest.cpp).
bool parse_thermal_status(const std::string & dumpsys_thermalservice, int & status);  // "Thermal Status: N"
bool parse_battery_temp_c(const std::string & dumpsys_battery, double & celsius);     // "temperature: 264" (tenths)

// True only when readable, status <= kGateMaxThermalStatus and battery <= kGateBatteryLimitC.
bool gate_passes(const ThermalGate & gate);
// Human-readable reason, e.g. "thermal status 2 (limit 1), battery 33.1 C (limit 32.5)".
std::string gate_reason(const ThermalGate & gate);
// Runs `dumpsys thermalservice` and `dumpsys battery` (popen) and fills the gate.
ThermalGate read_thermal_gate();

}  // namespace prof
