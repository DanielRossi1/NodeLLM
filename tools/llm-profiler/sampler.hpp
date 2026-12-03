// Background sampler: every interval it collects Sources and aggregates per current phase.
#pragma once
#include <atomic>
#include <condition_variable>
#include <map>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "sources.hpp"

namespace prof {

struct Agg {
    size_t n = 0;
    double sum = 0, min = 0, max = 0, first = 0, last = 0;
    void add(double v);
    double mean() const { return n ? sum / (double) n : 0; }
};

struct PhaseRecord {
    std::string name;
    double wall_ms = 0;
    std::map<std::string, Agg> metrics;
};

class Sampler {
public:
    // interval_ms <= 0 disables sampling (phases still get wall times).
    explicit Sampler(int interval_ms) : interval_ms_(interval_ms) {}
    ~Sampler() { stop(); }
    void start();
    void stop();
    // Closes the current phase (if any) and opens a new one. Pass "" to just close.
    void set_phase(const std::string & name);
    const std::vector<PhaseRecord> & phases() const { return phases_; }  // valid after stop()
    const Sources & sources() const { return sources_; }

private:
    void loop();
    void close_phase_locked();

    int interval_ms_;
    Sources sources_;
    std::thread th_;
    std::atomic<bool> run_{false};
    std::mutex mu_;
    std::condition_variable wake_;  // interrupts the interval wait on stop()
    std::vector<PhaseRecord> phases_;
    bool open_ = false;
    long long phase_start_ns_ = 0;
};

}  // namespace prof
