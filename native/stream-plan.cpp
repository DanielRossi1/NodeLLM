#include "stream-plan.hpp"
#include <algorithm>
#include <stdexcept>

namespace {
constexpr uint64_t kPartAlignment = 64; // SIMD kernels read tensors at their natural alignment; 64 covers every ggml type

uint64_t align_up(uint64_t value) { return (value + kPartAlignment - 1) / kPartAlignment * kPartAlignment; }

/** Adds a resident layer: counted in resident bytes, in fixed bytes when it is outside the block sequence. */
void add_resident(StreamPlan &plan, PlannedLayer layer) {
    plan.resident_bytes += layer.bytes;
    if (layer.layer < 0) plan.fixed_bytes += layer.bytes;
    else plan.resident_count++;
    plan.layers.push_back(std::move(layer));
}
} // namespace

PlannedLayer pack_layer(const LayerRanges &group) {
    PlannedLayer layer;
    layer.layer = group.layer;
    uint64_t cursor = 0;
    for (const auto &range : group.ranges) {
        layer.parts.push_back(PlannedPart{range.offset, range.size, cursor});
        cursor = align_up(cursor + range.size);
    }
    layer.bytes = cursor;
    return layer;
}

StreamPlan plan_streaming(const std::vector<LayerRanges> &groups, uint64_t budget_bytes, size_t ring_slots) {
    if (ring_slots < 2) throw std::invalid_argument("streaming ring needs at least two slots");
    std::vector<PlannedLayer> packed;
    uint64_t fixed_total = 0, blocks_total = 0, largest_block = 0;
    for (const auto &group : groups) {
        packed.push_back(pack_layer(group));
        if (group.layer < 0) fixed_total += packed.back().bytes;
        else { blocks_total += packed.back().bytes; largest_block = std::max(largest_block, packed.back().bytes); }
    }
    StreamPlan plan;
    if (fixed_total + blocks_total <= budget_bytes) { // everything fits: no streaming at all
        for (auto &layer : packed) add_resident(plan, std::move(layer));
        return plan;
    }
    const uint64_t ring_budget = static_cast<uint64_t>(ring_slots) * largest_block;
    plan.fits = fixed_total + ring_budget <= budget_bytes;
    uint64_t remaining = plan.fits ? budget_bytes - fixed_total - ring_budget : 0;
    bool prefix_open = true; // resident blocks form a prefix: the first block that does not fit starts the stream
    for (auto &layer : packed) {
        if (layer.layer < 0) { add_resident(plan, std::move(layer)); continue; }
        if (prefix_open && layer.bytes <= remaining) {
            remaining -= layer.bytes;
            add_resident(plan, std::move(layer));
            continue;
        }
        prefix_open = false;
        layer.streamed = true;
        plan.streamed_bytes += layer.bytes;
        plan.streamed_count++;
        plan.slot_bytes = std::max(plan.slot_bytes, layer.bytes);
        plan.layers.push_back(std::move(layer));
    }
    // A ring with more slots than streamed blocks only wastes memory; two slots are the minimum that pipelines.
    plan.ring_slots = plan.streamed_count == 0 ? 0 : std::max<size_t>(2, std::min(ring_slots, plan.streamed_count));
    return plan;
}

StreamPlan plan_expert_mapping(const std::vector<LayerRanges> &groups, uint64_t budget_bytes) {
    StreamPlan plan;
    plan.mode = StreamMode::ExpertMapping;
    for (const auto &group : groups) add_resident(plan, pack_layer(group));
    plan.fits = plan.resident_bytes <= budget_bytes;
    return plan;
}
