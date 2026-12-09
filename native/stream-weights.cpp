#include "stream-weights.hpp"
#include "streaming-gguf.hpp"
#include <algorithm>
#include <cstdio>
#include <stdexcept>
#include <string>

namespace {
int64_t as_field(uint64_t value) { return static_cast<int64_t>(value); }

std::string gigabytes(uint64_t bytes) {
    char text[32];
    std::snprintf(text, sizeof text, "%.1f GB", static_cast<double>(bytes) / 1e9);
    return text;
}

/** Tensors that stay in llama's mapping in expert mapping mode. */
std::vector<NamedRange> without_experts(const std::vector<NamedRange> &tensors) {
    std::vector<NamedRange> kept;
    for (const auto &tensor : tensors) if (!is_expert_tensor(tensor.name)) kept.push_back(tensor);
    return kept;
}

uint64_t expert_bytes(const std::vector<NamedRange> &tensors) {
    uint64_t total = 0;
    for (const auto &tensor : tensors) if (is_expert_tensor(tensor.name)) total += tensor.size;
    return total;
}
} // namespace

std::vector<int64_t> diagnostic_fields(const StreamDiagnostics &d) {
    return {as_field(d.ring_slots), as_field(d.slot_bytes), as_field(d.resident_layers), as_field(d.streamed_layers),
            as_field(d.resident_bytes), as_field(d.streamed_bytes_per_pass), as_field(d.fits),
            as_field(d.stats.passes), as_field(d.stats.reads), as_field(d.stats.bytes_read),
            as_field(d.stats.read_ns), as_field(d.stats.wait_ns),
            as_field(d.stats.last_pass_bytes), as_field(d.stats.last_pass_wait_ns),
            as_field(d.expert_mapping), as_field(d.mapped_expert_bytes),
            as_field(d.decode_tokens), as_field(d.major_faults), as_field(d.minor_faults),
            as_field(d.load_mode), as_field(d.budget_bytes)};
}

std::unique_ptr<StreamedWeights> StreamedWeights::open(const std::string &path, uint64_t budget_bytes, size_t ring_slots) {
    const auto tensors = read_graph_tensor_ranges(path);
    StreamPlan plan = plan_streaming(group_layers(tensors), budget_bytes, ring_slots);
    if (plan.streamed_count == 0) return nullptr; // the whole model fits: a plain mmap load
    uint64_t need = plan.fixed_bytes + static_cast<uint64_t>(ring_slots) * plan.slot_bytes;
    if (expert_bytes(tensors) > 0) { // mixture of experts: only the selected experts are read, so mapping them beats streaming
        StreamPlan mapping = plan_expert_mapping(group_layers(without_experts(tensors)), budget_bytes);
        mapping.mapped_bytes = expert_bytes(tensors);
        if (mapping.fits) return std::unique_ptr<StreamedWeights>(new StreamedWeights(without_experts(tensors), std::move(mapping), path));
        need = std::min(need, mapping.resident_bytes); // the smaller of the two plans is the one that was refused
    }
    if (!plan.fits) { // fail closed: loading without the ring would read past the budget
        throw std::runtime_error("Not enough free RAM to stream this model (needs " + gigabytes(need) + ", " +
            gigabytes(budget_bytes) + " free).");
    }
    return std::unique_ptr<StreamedWeights>(new StreamedWeights(tensors, std::move(plan), path));
}

StreamedWeights::StreamedWeights(const std::vector<NamedRange> &tensors, StreamPlan plan, const std::string &path)
    : reader_(path), plan_(std::move(plan)) {
    size_t blocks = 0;
    for (const auto &planned : plan_.layers) {
        layers_[planned.layer] = LayerMemory{planned, AlignedBuffer(), nullptr};
        if (planned.layer >= 0) blocks++;
    }
    for (size_t block = 0; block < blocks; ++block) {
        if (!layers_.count(static_cast<int>(block))) throw std::runtime_error("Streaming needs contiguous transformer blocks");
    }
    slots_.reserve(plan_.ring_slots);
    for (size_t slot = 0; slot < plan_.ring_slots; ++slot) slots_.emplace_back(plan_.slot_bytes);
    for (auto &[layer, memory] : layers_) {
        if (memory.planned.streamed) {
            memory.base = slots_[static_cast<size_t>(layer) % slots_.size()].get();
        } else {
            load_resident(memory);
        }
    }
    for (const auto &tensor : tensors) {
        if (tensor.size == 0) continue;
        const auto block = block_index(tensor.name);
        const auto &memory = layers_.at(block ? *block : outside_layer(tensor.name));
        const auto part = std::find_if(memory.planned.parts.begin(), memory.planned.parts.end(),
            [&tensor](const PlannedPart &candidate) { return candidate.file_offset == tensor.offset; });
        if (part == memory.planned.parts.end()) throw std::runtime_error("Streaming layout lost tensor " + tensor.name);
        tensor_data_[tensor.name] = memory.base + part->memory_offset;
    }
    if (plan_.ring_slots == 0) return; // expert mapping: nothing is streamed, llama maps the experts itself
    std::vector<bool> streamed(blocks, false);
    for (const auto &[layer, memory] : layers_) {
        if (memory.planned.streamed) streamed[static_cast<size_t>(layer)] = true;
    }
    walk_ = std::make_unique<StreamMarkerWalk>(static_cast<int>(blocks));
    ring_ = std::make_unique<StreamRing>(slots_.size(), std::move(streamed), [this](int layer, size_t slot) {
        return read_layer(layers_.at(layer), slots_[slot].get());
    });
}

void StreamedWeights::load_resident(LayerMemory &memory) {
    memory.resident = AlignedBuffer(memory.planned.bytes);
    memory.base = memory.resident.get();
    read_layer(memory, memory.base);
}

uint64_t StreamedWeights::read_layer(const LayerMemory &memory, uint8_t *destination) const {
    for (const auto &part : memory.planned.parts) reader_.read_exact(part.file_offset, part.bytes, destination + part.memory_offset);
    return memory.planned.bytes;
}

void *StreamedWeights::tensor_preset(const char *tensor_name, void *user_data) {
    const auto *weights = static_cast<const StreamedWeights *>(user_data);
    const auto found = weights->tensor_data_.find(tensor_name);
    return found == weights->tensor_data_.end() ? nullptr : found->second;
}

void StreamedWeights::account_decode(PageFaults before, PageFaults after, int32_t tokens) {
    decode_tokens_ += static_cast<uint64_t>(tokens > 0 ? tokens : 0);
    major_faults_ += counter_delta(before.major, after.major);
    minor_faults_ += counter_delta(before.minor, after.minor);
}

StreamDiagnostics StreamedWeights::diagnostics() const {
    StreamDiagnostics result;
    result.ring_slots = plan_.ring_slots;
    result.slot_bytes = plan_.slot_bytes;
    result.resident_layers = plan_.resident_count;
    result.streamed_layers = plan_.streamed_count;
    result.resident_bytes = plan_.resident_bytes;
    result.streamed_bytes_per_pass = plan_.streamed_bytes;
    result.fits = plan_.fits ? 1 : 0;
    result.expert_mapping = plan_.mode == StreamMode::ExpertMapping ? 1 : 0;
    result.mapped_expert_bytes = plan_.mapped_bytes;
    result.decode_tokens = decode_tokens_.load();
    result.major_faults = major_faults_.load();
    result.minor_faults = minor_faults_.load();
    if (ring_) result.stats = ring_->stats();
    return result;
}
