// Host test for storage-streaming layout and memory budget parsing (no model, no llama build).
// Build: g++ -std=c++17 -Wall -Wextra -Werror -I native native/streaming-layout-tests.cpp (see tools/check.sh).
#include "streaming-budget.hpp"
#include "streaming-layout.hpp"
#include <cstdio>
#include <cstdlib>
#include <optional>
#include <string>
#include <vector>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", message); std::exit(1); }
}

static void check_block_names() {
    expect(block_index("blk.0.attn_norm.weight") == 0, "block 0 parsed");
    expect(block_index("blk.35.ffn_down.weight") == 35, "two-digit block parsed");
    expect(!block_index("blk.x.attn_q.weight"), "non-numeric block rejected");
    expect(!block_index("blk.3"), "block without trailing dot rejected");
    expect(!block_index("blk."), "empty block index rejected");
    expect(!block_index("token_embd.weight"), "embedding is outside the block sequence");
    expect(!block_index("blk.99999999999999.x"), "oversized block index rejected");
}

static void check_grouping() {
    const std::vector<NamedRange> tensors = {
        {"output.weight", 900, 10}, {"blk.1.attn_q.weight", 300, 100}, {"token_embd.weight", 0, 200},
        {"blk.0.attn_q.weight", 100, 100}, {"blk.1.ffn_up.weight", 200, 50}, {"output_norm.weight", 910, 0},
        {"rope_freqs.weight", 250, 4}};
    const auto groups = group_layers(tensors);
    expect(groups.size() == 4, "pre, two blocks and post are grouped; empty tensors are skipped");
    expect(groups[0].layer == kPreLayer && groups[0].ranges.size() == 2, "pre group holds embeddings and rope_freqs");
    expect(groups[1].layer == 0 && groups[1].bytes() == 100, "block 0 bytes");
    expect(groups[2].layer == 1 && groups[2].ranges.size() == 2 && groups[2].ranges[0].offset == 200,
        "block 1 ranges sorted by offset");
    expect(groups[2].bytes() == 150, "block 1 bytes");
    expect(groups[3].layer == kPostLayer && groups[3].bytes() == 10, "output head is the post group");
    expect(group_layers({}).empty(), "no tensors, no layers");
}

static void check_budget() {
    expect(parse_mem_available("MemTotal: 100 kB\nMemAvailable:    2048 kB\n") == 2048u * 1024u, "MemAvailable in bytes");
    expect(!parse_mem_available("MemTotal: 100 kB\n"), "missing MemAvailable");
    expect(!parse_mem_available("MemAvailable: x kB\n"), "non-numeric MemAvailable");
    expect(!parse_mem_available("MemAvailable: 0 kB\n"), "zero MemAvailable is unusable");
    expect(prefetch_budget(4096, 1024) == 3072, "budget subtracts the margin");
    expect(prefetch_budget(1000, 1024) == 0, "margin above availability gives no budget");
    expect(prefetch_budget(std::nullopt, 1) == 0, "unknown availability gives no budget");
    expect(prefetch_budget(4096, 1024, 512) == 2560, "reserve (KV and compute) is subtracted from the budget");
    expect(prefetch_budget(4096, 1024, 3072) == 0, "reserve at or above the free bytes gives no budget");
    expect(prefetch_budget(4096, 1024, UINT64_MAX) == 0, "huge reserve does not wrap around");
}

/** Qwen3.5 stores its multi-token-prediction head as block 24 of a 25-block file; the graph runs blocks 0..23 only. */
static void check_graph_blocks() {
    const std::vector<NamedRange> tensors = {{"blk.0.attn_norm.weight", 0, 10}, {"blk.23.ffn_up.weight", 10, 10},
        {"blk.24.nextn.eh_proj.weight", 20, 10}, {"token_embd.weight", 30, 10}};
    const auto kept = without_unused_blocks(tensors, 24);
    expect(kept.size() == 3 && group_layers(kept).size() == 3, "the head block is dropped; blocks 0..23 and the embeddings stay");
    expect(without_unused_blocks(tensors, -1).size() == 4, "an unknown block count drops nothing");
    expect(without_unused_blocks(tensors, 25).size() == 4, "a block count above every block keeps all");
}

int main() {
    check_block_names();
    check_grouping();
    check_budget();
    check_graph_blocks();
    std::puts("streaming layout tests passed");
    return 0;
}
