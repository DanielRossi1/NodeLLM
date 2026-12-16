// Host check: the back-off plan per thermal band and the published band cell (band thresholds: Kotlin ThermalBand).
#include "thermal-band.hpp"
#include <cassert>
#include <cstdio>

int main() {
    const auto normal = thermal_plan(ThermalBand::Normal, 4);
    assert(normal.threads == 4 && normal.sleep_ms == 0 && normal.allow_warmup);
    assert(thermal_plan(ThermalBand::Warm, 4).threads == 4);
    const auto hot = thermal_plan(ThermalBand::Hot, 4);
    assert(hot.threads == 3 && hot.sleep_ms == 5 && hot.allow_warmup);
    assert(thermal_plan(ThermalBand::Hot, 1).threads == 1); // never below one thread
    const auto critical = thermal_plan(ThermalBand::Critical, 4);
    assert(critical.threads == 2 && critical.sleep_ms == 30 && !critical.allow_warmup);
    assert(thermal_plan(ThermalBand::Critical, 1).threads == 1); // a one-thread model is not raised
    publish_thermal_band(9);
    assert(current_thermal_band() == ThermalBand::Critical); // clamped
    publish_thermal_band(0);
    assert(current_thermal_band() == ThermalBand::Normal);
    std::puts("Thermal band checks passed");
    return 0;
}
