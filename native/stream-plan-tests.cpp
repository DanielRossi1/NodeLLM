// Host test for the streaming residency plan (pure: no model file, no llama build).
// Build: g++ -std=c++17 -Wall -Wextra -Werror -I native native/stream-plan-tests.cpp native/stream-plan.cpp
#include "stream-plan.hpp"
#include <cstdio>
#include <cstdlib>
#include <stdexcept>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", message); std::exit(1); }
}

static LayerRanges group(int layer, uint64_t offset, uint64_t bytes) {
    return LayerRanges{layer, {ByteRange{offset, bytes}}};
}

/** pre 128 B, four blocks of 1024 B, post 64 B (sizes are multiples of 64, so packing adds nothing): total 4288 B. */
static std::vector<LayerRanges> uniform_model() {
    return {group(kPreLayer, 0, 128), group(0, 128, 1024), group(1, 1152, 1024), group(2, 2176, 1024),
            group(3, 3200, 1024), group(kPostLayer, 4224, 64)};
}

static void check_packing_is_not_a_span() {
    // Tensors of block 0 sit at 0 and 5000; block 1 lies between them. Packing reads 2 x 1000 B, not the 5000 B span.
    const LayerRanges scattered{0, {ByteRange{0, 1000}, ByteRange{5000, 1000}}};
    const PlannedLayer packed = pack_layer(scattered);
    expect(packed.bytes == 2048, "packed size is the sum of aligned tensor ranges");
    expect(packed.parts.size() == 2 && packed.parts[1].memory_offset == 1024, "second tensor starts at the aligned offset");
    expect(packed.parts[0].file_offset == 0 && packed.parts[1].file_offset == 5000, "parts keep their file offsets");
}

static void check_everything_fits() {
    const StreamPlan plan = plan_streaming(uniform_model(), 4288, 3);
    expect(plan.streamed_count == 0 && plan.ring_slots == 0, "a model within budget is not streamed");
    expect(plan.resident_bytes == 4288 && plan.fits, "all resident when the whole model fits");
    expect(plan.resident_count == 4 && plan.mode == StreamMode::BlockStreaming, "every block resident");
}

static void check_prefix_then_stream() {
    // fixed 192 + two slots x 1024 = 2240; the remaining 1024 keeps block 0 resident, blocks 1-3 stream.
    const StreamPlan plan = plan_streaming(uniform_model(), 3264, 2);
    expect(plan.fits, "fixed bytes and ring fit");
    expect(plan.resident_count == 1 && plan.streamed_count == 3, "leading block resident, rest streamed");
    expect(!plan.layers[1].streamed && plan.layers[1].layer == 0, "block 0 is the resident prefix");
    expect(plan.layers[2].streamed && plan.layers[3].streamed && plan.layers[4].streamed, "blocks 1-3 streamed");
    expect(plan.streamed_bytes == 3072 && plan.slot_bytes == 1024, "streamed bytes and slot size");
    expect(plan.ring_slots == 2, "two ring slots as requested");
    expect(plan.resident_bytes == 192 + 1024, "resident bytes are fixed plus the resident prefix");
}

static void check_prefix_stops_at_first_miss() {
    // Blocks 500, 2000, then eight of 500 B (packed 512, 2048, 512). Budget 5000 leaves 904 after two 2048 B slots:
    // block 0 stays resident; block 1 does not fit, so every later block streams, even those that would fit.
    std::vector<LayerRanges> model;
    const uint64_t sizes[] = {500, 2000, 500, 500, 500, 500, 500, 500, 500, 500};
    uint64_t offset = 0;
    for (int layer = 0; layer < 10; ++layer) {
        model.push_back(group(layer, offset, sizes[layer]));
        offset += sizes[layer];
    }
    const StreamPlan plan = plan_streaming(model, 5000, 2);
    expect(!plan.layers[0].streamed && plan.layers[1].streamed, "block 0 resident, block 1 streamed");
    bool later_streamed = true;
    for (size_t index = 2; index < plan.layers.size(); ++index) later_streamed = later_streamed && plan.layers[index].streamed;
    expect(later_streamed, "a block after the first miss streams even when it is small");
    expect(plan.slot_bytes == 2048 && plan.streamed_bytes == 2048 + 8 * 512, "slot holds the largest packed block");
}

static void check_budget_too_small() {
    const StreamPlan plan = plan_streaming(uniform_model(), 1000, 3);
    expect(!plan.fits, "budget below fixed bytes plus ring is reported");
    expect(plan.streamed_count == 4 && plan.resident_count == 0, "nothing resident when the budget is exhausted");
}

static void check_ring_size_rules() {
    bool rejected = false;
    try { plan_streaming(uniform_model(), 1000, 1); } catch (const std::invalid_argument &) { rejected = true; }
    expect(rejected, "a single-slot ring is rejected");
    // Three blocks of 100 B (packed 128) and a budget below the whole model: a four-slot ring is capped to the three blocks.
    const std::vector<LayerRanges> small = {group(0, 0, 100), group(1, 100, 100), group(2, 200, 100)};
    const StreamPlan plan = plan_streaming(small, 299, 4);
    expect(plan.streamed_count == 3 && plan.ring_slots == 3, "ring is capped to the streamed block count");
}

/** Whatever budget is given, a fitting plan keeps resident bytes plus the ring within the budget (the RAM cap). */
static void check_resident_and_ring_within_budget() {
    const auto model = uniform_model();
    for (uint64_t budget = 0; budget <= 4400; budget += 37) {
        for (size_t slots = 2; slots <= 4; ++slots) {
            const StreamPlan plan = plan_streaming(model, budget, slots);
            if (!plan.fits || plan.streamed_count == 0) continue;
            expect(plan.resident_bytes + plan.ring_slots * plan.slot_bytes <= budget, "resident plus ring within budget");
            expect(plan.ring_slots >= 2 && plan.ring_slots <= slots, "ring size between two and the requested slots");
        }
    }
    const StreamPlan tight = plan_streaming(model, 2300, 2);
    expect(tight.fits && tight.resident_bytes + tight.ring_slots * tight.slot_bytes <= 2300, "tight budget respected");
}

/** Mixture of experts: only the non-expert groups are planned; they stay resident and nothing is streamed. */
static void check_expert_mapping() {
    const std::vector<LayerRanges> non_expert = {group(kPreLayer, 0, 128), group(0, 128, 200), group(1, 328, 200)};
    const StreamPlan fitting = plan_expert_mapping(non_expert, 128 + 256 + 256);
    expect(fitting.mode == StreamMode::ExpertMapping && fitting.fits, "non-expert tensors fit the budget");
    expect(fitting.streamed_count == 0 && fitting.ring_slots == 0, "expert mapping streams nothing");
    expect(fitting.resident_bytes == 128 + 256 + 256 && fitting.resident_count == 2, "non-expert tensors are resident");
    expect(fitting.fixed_bytes == 128, "token tensors are fixed");
    const StreamPlan refused = plan_expert_mapping(non_expert, 600);
    expect(!refused.fits, "non-expert tensors over the budget are not mapped");
}

int main() {
    check_packing_is_not_a_span();
    check_resident_and_ring_within_budget();
    check_everything_fits();
    check_prefix_then_stream();
    check_prefix_stops_at_first_miss();
    check_budget_too_small();
    check_ring_size_rules();
    check_expert_mapping();
    std::puts("streaming plan tests passed");
    return 0;
}
