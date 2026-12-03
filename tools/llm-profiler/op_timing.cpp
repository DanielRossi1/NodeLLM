#include "op_timing.hpp"

#include <algorithm>

#include "ggml-backend.h"
#include "ggml.h"
#include "sysfs.hpp"

namespace prof {

bool OpTimer::callback(ggml_tensor * t, bool ask, void * user) {
    return static_cast<OpTimer *>(user)->on_node(t, ask);
}

void OpTimer::begin_decode() { prev_ns_ = monotonic_ns(); }

void OpTimer::reset() {
    stats_.clear();
    gap_ = OpStat{};
    prev_ns_ = 0;
}

bool OpTimer::on_node(ggml_tensor * t, bool ask) {
    long long now = monotonic_ns();
    double ms = prev_ns_ ? (double) (now - prev_ns_) / 1e6 : 0.0;
    prev_ns_ = now;
    if (ask) {  // time since the last callback was scheduler overhead, not node compute
        gap_.count++;
        gap_.total_ms += ms;
        return true;
    }
    const char * op = ggml_op_desc(t);
    const char * buf = t->buffer ? ggml_backend_buffer_name(t->buffer) : "(no buffer)";
    OpStat & s = stats_[Key(op, buf)];
    if (s.count == 0) { s.op = op; s.buffer = buf; }
    s.count++;
    s.total_ms += ms;
    return true;
}

std::vector<OpStat> OpTimer::sorted() const {
    std::vector<OpStat> r;
    for (const auto & kv : stats_) r.push_back(kv.second);
    OpStat g = gap_;
    g.op = "(scheduler gap)";
    g.buffer = "-";
    r.push_back(g);
    std::sort(r.begin(), r.end(), [](const OpStat & a, const OpStat & b) { return a.total_ms > b.total_ms; });
    return r;
}

double OpTimer::total_ms() const {
    double t = gap_.total_ms;
    for (const auto & kv : stats_) t += kv.second.total_ms;
    return t;
}

}  // namespace prof
