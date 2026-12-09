#pragma once
// Timing rules of continuous batching (docs/continuous-batching.md), pure and tested on the host with explicit
// timestamps (batch-budget-tests.cpp): the dynamic gather window, the per-lane turnaround estimate and the cost model
// that sizes prefill pieces so a decoding lane is delayed by a bounded time.
#include <algorithm>
#include <array>
#include <cstdint>

/**
 * Gather window in microseconds: twice the slowest lane's turnaround (sample + emit + resubmit), at least 0.5 ms, at most
 * 15 % of a decode step clamped to 3..25 ms, so a slow lane never holds the others for longer than a step is worth.
 * Before any turnaround is measured the window is that upper bound.
 */
inline long gather_window_us(double max_turnaround_us, double step_us) {
    const double cap = std::clamp(0.15 * step_us, 3000.0, 25000.0);
    if (max_turnaround_us <= 0) return static_cast<long>(cap);
    return static_cast<long>(std::clamp(2.0 * max_turnaround_us, 500.0, cap));
}

/** Per-lane EMA of the time between "step finished for this lane" and "lane submits again". Timestamps in microseconds. */
class TurnaroundTracker {
public:
    static constexpr int kLanes = 8;
    static constexpr int64_t kStaleUs = 1000000; // a lane silent for a second no longer counts
    void step_done(int lane, int64_t now_us) { if (valid(lane)) done_[lane] = now_us; }
    void submitted(int lane, int64_t now_us) {
        if (!valid(lane) || done_[lane] < 0) return;
        const double sample = static_cast<double>(now_us - done_[lane]);
        ema_[lane] = ema_[lane] > 0 ? 0.7 * ema_[lane] + 0.3 * sample : sample;
        seen_[lane] = now_us;
        done_[lane] = -1;
    }
    double max_turnaround_us(int64_t now_us) const {
        double largest = 0;
        for (int lane = 0; lane < kLanes; ++lane)
            if (seen_[lane] >= 0 && now_us - seen_[lane] < kStaleUs) largest = std::max(largest, ema_[lane]);
        return largest;
    }
private:
    static bool valid(int lane) { return lane >= 0 && lane < kLanes; }
    std::array<int64_t, kLanes> done_ = filled(-1), seen_ = filled(-1);
    std::array<double, kLanes> ema_{};
    static std::array<int64_t, kLanes> filled(int64_t value) { std::array<int64_t, kLanes> out; out.fill(value); return out; }
};

/**
 * Step time = T0[D] + t_p * prefill tokens, learned online: T0[D] from steps with D decoding lanes and no prefill, t_p from
 * the excess of mixed steps. prefill_budget() returns how many prompt tokens may ride a step so that it lasts at most
 * T0[D] * (1 + kappa): kappa 1 when the master decodes, 2 otherwise. Multiple of 8, at least 32; -1 while nothing is measured.
 * t_p falls back to the per-token time of pure prefill steps (an upper bound) until a mixed step is seen.
 */
class StepCostModel {
public:
    static constexpr int kMaxDecoders = 8;
    static constexpr int kMinimumPiece = 32; // a short prompt is never split: a split changes the rounding of a recurrent state
    void record(int decoders, int prefill_tokens, double ms) {
        if (ms <= 0 || decoders < 0 || decoders > kMaxDecoders) return;
        if (prefill_tokens == 0 && decoders > 0) blend(t0_[decoders], ms);
        else if (prefill_tokens > 0 && decoders == 0) blend(pure_, ms / prefill_tokens); // upper bound: includes the weight read
        else if (prefill_tokens > 0 && t0_for(decoders) > 0 && ms > t0_for(decoders)) blend(mixed_, (ms - t0_for(decoders)) / prefill_tokens);
    }
    double t0_for(int decoders) const { // nearest measured count: the step time barely depends on D for small D
        for (int distance = 0; distance <= kMaxDecoders; ++distance) {
            if (decoders - distance >= 1 && t0_[decoders - distance] > 0) return t0_[decoders - distance];
            if (decoders + distance <= kMaxDecoders && t0_[decoders + distance] > 0) return t0_[decoders + distance];
        }
        return 0;
    }
    double token_ms() const { return mixed_ > 0 ? mixed_ : pure_; }
    int prefill_budget(int decoders, bool master_decoding, int n_batch) const {
        const double base = t0_for(decoders);
        if (decoders < 1 || base <= 0 || token_ms() <= 0) return -1;
        const int tokens = static_cast<int>(base * (master_decoding ? 1.0 : 2.0) / token_ms());
        return std::clamp(tokens / 8 * 8, std::min(kMinimumPiece, n_batch), n_batch);
    }
private:
    static void blend(double &value, double sample) { value = value > 0 ? 0.8 * value + 0.2 * sample : sample; }
    std::array<double, kMaxDecoders + 1> t0_{};
    double mixed_ = 0, pure_ = 0;
};
