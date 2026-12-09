#include "streaming-setup.hpp"
#include "kv-growth-guard.hpp"
#include "placement.hpp"
#include "streaming-budget.hpp"
#include "streaming-gguf.hpp"

StreamingLoad open_streamed_weights(const std::string &path, uint64_t margin_bytes, uint64_t reserve_bytes, int placement) {
    const auto available = read_available_memory();
    const uint64_t budget = prefetch_budget(available, margin_bytes, reserve_bytes);
    StreamingLoad load;
    load.budget_bytes = budget;
    const PageCachePlan page_cache = dense_page_cache_plan(read_graph_tensor_ranges(path), page_cache_room(available, reserve_bytes), placement,
                                                           graph_repeats_blocks(path));
    if (page_cache.page_cache) {
        load.populate = page_cache.populate;
        load.decision = load_decision_line(load.mode, budget, 0, 0, 0, 0); // PLAIN_MMAP: the page cache decides, no resident prefix and no ring
        return load;
    }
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
