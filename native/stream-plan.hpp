#pragma once
// Residency plan for weight streaming (pure, no llama/ggml). Two modes:
//  - block streaming: the layers in order, leading blocks resident (a prefix), the rest read per pass into ring slots;
//  - expert mapping (mixture of experts): every non-expert tensor resident; expert tensors stay in llama's file mapping
//    so only the experts a token selects are paged in. No ring, no reads by NodeLLM.
// A layer's tensors are packed contiguously in its memory (64-byte aligned), not spanned as file bytes: GGUF stores
// tensors in model-definition order, so a block's tensors are scattered and a span would read other layers' bytes.
#include "streaming-layout.hpp"
#include <cstddef>
#include <cstdint>
#include <vector>

/** One tensor range of a layer: read from file_offset into the layer memory at memory_offset. */
struct PlannedPart {
    uint64_t file_offset = 0;
    uint64_t bytes = 0;
    uint64_t memory_offset = 0;
};

struct PlannedLayer {
    int layer = 0;             // kPreLayer, kPostLayer or block index
    bool streamed = false;     // read per pass into ring slot (layer % ring_slots)
    uint64_t bytes = 0;        // packed size: resident buffer or ring slot size for this layer
    std::vector<PlannedPart> parts; // one per tensor range, in file order
};

enum class StreamMode { BlockStreaming, ExpertMapping };

struct StreamPlan {
    StreamMode mode = StreamMode::BlockStreaming;
    std::vector<PlannedLayer> layers; // same order as the input groups (pre, blocks ascending, post)
    size_t ring_slots = 0;            // 0 when nothing is streamed
    uint64_t slot_bytes = 0;          // largest streamed layer: every ring slot has this size
    uint64_t resident_bytes = 0;      // anonymous bytes held for resident layers
    uint64_t streamed_bytes = 0;      // bytes read from storage per pass
    uint64_t fixed_bytes = 0;         // non-block layers: always resident
    size_t streamed_count = 0;        // number of streamed blocks
    size_t resident_count = 0;        // number of resident blocks
    uint64_t mapped_bytes = 0;        // expert mode: expert tensor bytes left to llama's file mapping
    bool fits = true;                 // false when the resident part plus the ring exceed the budget
};

/** Packed size of a layer: each range 64-byte aligned, in file order. Fills `parts` and returns the total. */
PlannedLayer pack_layer(const LayerRanges &group);

/**
 * Plans block streaming within `budget_bytes` with `ring_slots` slots. Everything fits: nothing is streamed. Otherwise the
 * ring takes ring_slots * largest packed block and the leading blocks stay resident while they fit. Throws below 2 slots.
 */
StreamPlan plan_streaming(const std::vector<LayerRanges> &groups, uint64_t budget_bytes, size_t ring_slots);

/** Expert mapping: `groups` are the non-expert tensors, all resident. fits is false when they exceed the budget. */
StreamPlan plan_expert_mapping(const std::vector<LayerRanges> &groups, uint64_t budget_bytes);
