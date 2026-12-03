#include "sampler.hpp"

#include <algorithm>
#include <chrono>

#include "sysfs.hpp"

namespace prof {

void Agg::add(double v) {
    if (n == 0) { min = max = first = v; }
    min = std::min(min, v);
    max = std::max(max, v);
    last = v;
    sum += v;
    ++n;
}

void Sampler::start() {
    run_ = true;
    if (interval_ms_ > 0) th_ = std::thread([this] { loop(); });
}

void Sampler::stop() {
    if (!run_.exchange(false)) return;
    wake_.notify_all();
    if (th_.joinable()) th_.join();
    std::lock_guard<std::mutex> lk(mu_);
    close_phase_locked();
}

void Sampler::close_phase_locked() {
    if (!open_) return;
    phases_.back().wall_ms = (double) (monotonic_ns() - phase_start_ns_) / 1e6;
    open_ = false;
}

void Sampler::set_phase(const std::string & name) {
    std::lock_guard<std::mutex> lk(mu_);
    close_phase_locked();
    if (name.empty()) return;
    phases_.push_back(PhaseRecord{});
    phases_.back().name = name;
    phase_start_ns_ = monotonic_ns();
    open_ = true;
}

void Sampler::loop() {
    long long prev = 0;
    std::vector<Sample> tick;
    while (run_) {
        long long now = monotonic_ns();
        tick.clear();
        sources_.collect(prev ? (double) (now - prev) / 1e9 : 0.0, tick);
        prev = now;
        std::unique_lock<std::mutex> lk(mu_);
        if (open_) for (const auto & s : tick) phases_.back().metrics[s.first].add(s.second);
        wake_.wait_for(lk, std::chrono::milliseconds(interval_ms_), [this] { return !run_.load(); });
    }
}

}  // namespace prof
