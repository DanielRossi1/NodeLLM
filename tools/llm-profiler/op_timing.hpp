// Per-node op timing through llama_context_params.cb_eval.
// WARNING: returning true on every "ask" forces the scheduler to evaluate and synchronise node by
// node, which inflates totals and removes backend overlap. Use for relative attribution only.
#pragma once
#include <map>
#include <string>
#include <utility>
#include <vector>

struct ggml_tensor;

namespace prof {

struct OpStat {
    std::string op, buffer;
    long long count = 0;
    double total_ms = 0;
};

class OpTimer {
public:
    static bool callback(ggml_tensor * t, bool ask, void * user);  // ggml_backend_sched_eval_callback
    void begin_decode();                  // reset the "previous callback" timestamp
    std::vector<OpStat> sorted() const;   // by total_ms, descending (includes the gap bucket)
    double total_ms() const;
    void reset();

private:
    bool on_node(ggml_tensor * t, bool ask);
    using Key = std::pair<const char *, const char *>;
    std::map<Key, OpStat> stats_;
    OpStat gap_;           // time between node completion and the next ask (scheduler overhead)
    long long prev_ns_ = 0;
};

}  // namespace prof
