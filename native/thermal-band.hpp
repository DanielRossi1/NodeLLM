#pragma once
// Thermal back-off for generation. Kotlin classifies the device state (PowerManager thermal status and
// getThermalHeadroom, see docs/decode-speed.md) into one of four bands and publishes it here; the decode loop reads the
// atomic between tokens and applies thermal_plan(). Pure policy, no llama, so the thresholds are host-tested.
#include <algorithm>
#include <atomic>
#include <cstdint>

enum class ThermalBand : int { Normal = 0, Warm = 1, Hot = 2, Critical = 3 };

/** What the decode loop does in a band. `threads` caps both the decode and the batch thread count. */
struct ThermalPlan { int threads; int sleep_ms; bool allow_warmup; };

inline constexpr int kThermalHotSleepMs = 5;
inline constexpr int kThermalCriticalSleepMs = 30;
inline constexpr int kThermalCriticalThreads = 2;

/** Normal and Warm run at full speed (Warm is only a signal for the power-efficiency hint on the Kotlin side). */
inline ThermalPlan thermal_plan(ThermalBand band, int base_threads) {
    switch (band) {
        case ThermalBand::Hot: return {std::max(1, base_threads - 1), kThermalHotSleepMs, true};
        case ThermalBand::Critical: return {std::max(1, std::min(base_threads, kThermalCriticalThreads)), kThermalCriticalSleepMs, false};
        default: return {base_threads, 0, true};
    }
}

/** Band from the platform signals: status is PowerManager.THERMAL_STATUS_* (0..6), headroom the forecast ratio (NaN = unknown). */
inline ThermalBand classify_thermal(int status, float headroom) {
    if (status >= 4 || headroom >= 1.0f) return ThermalBand::Critical;
    if (status == 3 || headroom >= 0.95f) return ThermalBand::Hot;
    if (headroom >= 0.80f) return ThermalBand::Warm; // NaN compares false: an unknown headroom never raises the band
    return ThermalBand::Normal;
}

/** Device-wide, written by the thermal listener thread and read by the decode loop. */
inline std::atomic<int> &thermal_band_cell() {
    static std::atomic<int> cell{0};
    return cell;
}
inline ThermalBand current_thermal_band() {
    return static_cast<ThermalBand>(thermal_band_cell().load(std::memory_order_relaxed));
}
inline void publish_thermal_band(int band) {
    thermal_band_cell().store(std::clamp(band, 0, 3), std::memory_order_relaxed);
}
