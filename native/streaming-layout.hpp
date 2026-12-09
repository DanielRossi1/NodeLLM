#pragma once
// Pure layer map for storage streaming: groups GGUF tensor byte ranges per transformer block (no llama/ggml dependency).
#include <algorithm>
#include <cstdint>
#include <optional>
#include <string>
#include <vector>

struct NamedRange { std::string name; uint64_t offset; uint64_t size; }; // absolute file offset and byte size

struct ByteRange { uint64_t offset; uint64_t size; };

/** Layer numbers: blocks are 0..N-1; embeddings and the output head are grouped outside the block sequence. */
constexpr int kPreLayer = -1;   // token_embd, rope_freqs and other non-block tensors before the first block
constexpr int kPostLayer = -2;  // output, output_norm and other tensors after the last block

struct LayerRanges { int layer; std::vector<ByteRange> ranges; uint64_t bytes() const {
    uint64_t total = 0; for (const auto &range : ranges) total += range.size; return total; } };

/** "blk.<N>.<rest>" -> N; names outside the block sequence return nullopt. */
inline std::optional<int> block_index(const std::string &name) {
    static const std::string prefix = "blk.";
    if (name.compare(0, prefix.size(), prefix) != 0) return std::nullopt;
    size_t cursor = prefix.size(), value = 0;
    if (cursor >= name.size() || name[cursor] < '0' || name[cursor] > '9') return std::nullopt;
    while (cursor < name.size() && name[cursor] >= '0' && name[cursor] <= '9') {
        value = value * 10 + static_cast<size_t>(name[cursor] - '0');
        if (value > 1000000) return std::nullopt;
        ++cursor;
    }
    if (cursor >= name.size() || name[cursor] != '.') return std::nullopt;
    return static_cast<int>(value);
}

/** Routed expert matrices of a mixture-of-experts model ("blk.N.ffn_gate_exps.weight" and siblings). Routers and shared experts are not. */
inline bool is_expert_tensor(const std::string &name) {
    static const std::string suffix = "_exps.weight";
    return name.size() >= suffix.size() && name.compare(name.size() - suffix.size(), suffix.size(), suffix) == 0;
}

/** Drops the tensors of blocks at or beyond `graph_blocks` (multi-token-prediction heads): the decoded graph never runs them, so
 *  streaming them would leave a block without a marker and the sweep could never complete. Unknown count (<0): nothing dropped. */
inline std::vector<NamedRange> without_unused_blocks(const std::vector<NamedRange> &tensors, int64_t graph_blocks) {
    if (graph_blocks < 0) return tensors;
    std::vector<NamedRange> kept;
    for (const auto &tensor : tensors) {
        const auto block = block_index(tensor.name);
        if (!block || *block < graph_blocks) kept.push_back(tensor);
    }
    return kept;
}

/** Non-block tensors: "output*" belongs to the post group, everything else (token_embd, rope_freqs) to the pre group. */
inline int outside_layer(const std::string &name) {
    return name.compare(0, 6, "output") == 0 ? kPostLayer : kPreLayer;
}

/** Groups tensors into layers, ordered: pre group (if any), blocks ascending, post group (if any). */
inline std::vector<LayerRanges> group_layers(const std::vector<NamedRange> &tensors) {
    std::vector<LayerRanges> groups;
    auto groupFor = [&groups](int layer) -> LayerRanges & {
        for (auto &group : groups) if (group.layer == layer) return group;
        groups.push_back(LayerRanges{layer, {}});
        return groups.back();
    };
    for (const auto &tensor : tensors) {
        const auto block = block_index(tensor.name);
        const int layer = block ? *block : outside_layer(tensor.name);
        if (tensor.size > 0) groupFor(layer).ranges.push_back(ByteRange{tensor.offset, tensor.size});
    }
    std::sort(groups.begin(), groups.end(), [](const LayerRanges &a, const LayerRanges &b) {
        const auto rank = [](int layer) { return layer == kPreLayer ? -1000000 : layer == kPostLayer ? 1000000 : layer; };
        return rank(a.layer) < rank(b.layer);
    });
    for (auto &group : groups) std::sort(group.ranges.begin(), group.ranges.end(),
        [](const ByteRange &a, const ByteRange &b) { return a.offset < b.offset; });
    return groups;
}
