// Host check: thermal band classification and the back-off plan per band.
#include "thermal-band.hpp"
#include <cassert>
#include <cmath>
#include <cstdio>

int main() {
    assert(classify_thermal(0, 0.1f) == ThermalBand::Normal);
    assert(classify_thermal(2, 0.79f) == ThermalBand::Normal);
    assert(classify_thermal(0, 0.80f) == ThermalBand::Warm);
    assert(classify_thermal(0, 0.95f) == ThermalBand::Hot);
    assert(classify_thermal(3, 0.0f) == ThermalBand::Hot);
    assert(classify_thermal(0, 1.0f) == ThermalBand::Critical);
    assert(classify_thermal(4, 0.1f) == ThermalBand::Critical);
    assert(classify_thermal(6, std::nanf("")) == ThermalBand::Critical);
    assert(classify_thermal(1, std::nanf("")) == ThermalBand::Normal); // unknown headroom, calm status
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
