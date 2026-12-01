#include "streaming-setup.hpp"
#include "streaming-budget.hpp"
#include <fstream>
#include <sstream>

namespace {
std::optional<uint64_t> read_meminfo_available() {
    std::ifstream meminfo("/proc/meminfo");
    std::stringstream text;
    text << meminfo.rdbuf();
    return parse_mem_available(text.str());
}
} // namespace

StreamingLoad open_streamed_weights(const std::string &path, uint64_t margin_bytes, uint64_t reserve_bytes) {
    const uint64_t budget = prefetch_budget(read_meminfo_available(), margin_bytes, reserve_bytes);
    StreamingLoad load;
    load.budget_bytes = budget;
    load.weights = StreamedWeights::open(path, budget, kStreamingRingSlots);
    StreamDiagnostics diagnostics;
    if (load.weights) {
        diagnostics = load.weights->diagnostics();
        load.mode = load.weights->streams_blocks() ? LoadMode::BlockStream : LoadMode::ExpertMap;
    }
    load.decision = load_decision_line(load.mode, budget, diagnostics.resident_bytes, diagnostics.mapped_expert_bytes,
                                       diagnostics.ring_slots, diagnostics.slot_bytes);
    return load;
}
