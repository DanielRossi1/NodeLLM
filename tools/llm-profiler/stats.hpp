// Percentile / summary helpers over a sample vector.
#pragma once
#include <algorithm>
#include <cmath>
#include <string>
#include <vector>

namespace prof {

// Linear-interpolated percentile (p in [0,100]) of an already sorted vector.
inline double percentile_sorted(const std::vector<double> & s, double p) {
    if (s.empty()) return NAN;
    if (s.size() == 1) return s[0];
    double pos = p / 100.0 * (double) (s.size() - 1);
    size_t lo = (size_t) std::floor(pos), hi = (size_t) std::ceil(pos);
    return s[lo] + (s[hi] - s[lo]) * (pos - (double) lo);
}

struct Summary {
    size_t n = 0;
    double mean = NAN, p50 = NAN, p90 = NAN, p99 = NAN, min = NAN, max = NAN;  // p50 is the median
};

// kB -> MiB text. An unread value is stored as -1 and must print as n/a, not as a negative size.
inline std::string format_mib(long long kb) { return kb < 0 ? "n/a" : std::to_string(kb / 1024); }

inline Summary summarize(std::vector<double> v) {
    Summary r;
    r.n = v.size();
    if (v.empty()) return r;
    std::sort(v.begin(), v.end());
    double sum = 0;
    for (double x : v) sum += x;
    r.mean = sum / (double) v.size();
    r.p50 = percentile_sorted(v, 50);
    r.p90 = percentile_sorted(v, 90);
    r.p99 = percentile_sorted(v, 99);
    r.min = v.front();
    r.max = v.back();
    return r;
}

}  // namespace prof
