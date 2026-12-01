// Host checks for prefix reuse modes (no llama): a fake memory stands for the llama KV/recurrent state.
// Partial-kv truncates leftovers; exact-state never truncates, reuses only exact snapshots and never continues leftovers.
#include "prefix-reuse-mode.hpp"
#include <cstddef>
#include <cstdio>
#include <cstdlib>
#include <map>
#include <string>
#include <vector>

namespace {
using Tokens = std::vector<int>;

void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}

/** Stands for one sequence of llama memory: [cells] are the decoded positions in order. */
struct FakeMemory {
    Tokens cells;
    bool truncates = true; // false: llama refuses partial seq_rm (recurrent state)
    int seq_rm_calls = 0, clear_calls = 0;
    bool seq_rm(size_t from) {
        ++seq_rm_calls;
        if (!truncates) return false;
        if (from < cells.size()) cells.resize(from);
        return true;
    }
    void clear() { ++clear_calls; cells.clear(); }
};

/** Prefix-only snapshots keyed by their exact tokens, like PrefixSnapshotStore with one key. */
using Store = std::map<Tokens, Tokens>;

/** Mirrors the request flow of generate(): candidate, plan (restore or capture), settle, then decode the rest. */
struct Turn { size_t reused; bool restored; };
Turn run_turn(PrefixReuseMode mode, const Tokens &prompt, size_t boundary, FakeMemory &memory, Store &store) {
    size_t common = 0; // leftover tokens that match the prompt from the start; the last prompt token is always decoded
    while (common + 1 < prompt.size() && common < memory.cells.size() && memory.cells[common] == prompt[common]) ++common;
    size_t candidate = candidate_reuse(mode, common);
    Tokens head(prompt.begin(), prompt.begin() + static_cast<std::ptrdiff_t>(boundary));
    size_t reused = candidate;
    bool restored = false;
    if (boundary > candidate && store.count(head)) { // exact restore: the whole snapshot replaces the memory
        memory.cells = store[head];
        reused = boundary;
        restored = true;
    }
    reused = settle_turn_memory(mode, reused, memory);
    if (!restored && reused == 0 && boundary > 0) { // capture: decode exactly the boundary, then save it
        memory.cells.assign(prompt.begin(), prompt.begin() + static_cast<std::ptrdiff_t>(boundary));
        store[head] = memory.cells;
        reused = boundary;
    }
    if (reused < prompt.size()) memory.cells.insert(memory.cells.end(), prompt.begin() + static_cast<std::ptrdiff_t>(
        memory.cells.size()), prompt.end());
    return {reused, restored};
}

void mode_and_candidate_checks() {
    expect(prefix_reuse_mode_for(false) == PrefixReuseMode::PartialKv, "attention models use partial-kv");
    expect(prefix_reuse_mode_for(true) == PrefixReuseMode::ExactState, "recurrent or hybrid models use exact-state");
    expect(std::string(prefix_reuse_mode_name(PrefixReuseMode::ExactState)) == "exact-state", "exact-state log name");
    expect(std::string(prefix_reuse_mode_name(PrefixReuseMode::PartialKv)) == "partial-kv", "partial-kv log name");
    expect(candidate_reuse(PrefixReuseMode::PartialKv, 42) == 42, "partial-kv keeps the leftover candidate");
    expect(candidate_reuse(PrefixReuseMode::ExactState, 42) == 0, "exact-state never continues leftover state");
}

void settle_checks() {
    FakeMemory partial; partial.cells = {1, 2, 3, 4};
    expect(settle_turn_memory(PrefixReuseMode::PartialKv, 2, partial) == 2, "partial-kv truncates to the reused tokens");
    expect(partial.cells == Tokens({1, 2}) && partial.seq_rm_calls == 1 && partial.clear_calls == 0, "truncation keeps the head");

    FakeMemory refused; refused.cells = {1, 2, 3}; refused.truncates = false;
    expect(settle_turn_memory(PrefixReuseMode::PartialKv, 2, refused) == 0, "refused truncation falls back to empty");
    expect(refused.cells.empty() && refused.clear_calls == 1, "refused truncation clears memory");

    FakeMemory empty_partial; empty_partial.cells = {9};
    expect(settle_turn_memory(PrefixReuseMode::PartialKv, 0, empty_partial) == 0 && empty_partial.cells.empty(), "no reuse clears");
    expect(empty_partial.seq_rm_calls == 0, "no reuse never calls seq_rm");

    // exact-state: even a memory that would accept truncation is never asked for a partial range.
    FakeMemory exact; exact.cells = {1, 2, 3, 4}; exact.truncates = true;
    expect(settle_turn_memory(PrefixReuseMode::ExactState, 4, exact) == 4, "exact restore is kept as is");
    expect(exact.seq_rm_calls == 0 && exact.clear_calls == 0 && exact.cells.size() == 4, "exact-state never truncates");
    expect(settle_turn_memory(PrefixReuseMode::ExactState, 0, exact) == 0 && exact.cells.empty(), "exact-state zero empties memory");
    expect(exact.seq_rm_calls == 0, "exact-state zero does not call seq_rm");
}

void multi_turn_checks() {
    const Tokens system{1, 2, 3, 4, 5, 6, 7, 8};
    auto with = [&](Tokens user) { Tokens prompt = system; prompt.insert(prompt.end(), user.begin(), user.end()); return prompt; };
    const Tokens turn1 = with({20, 21, 22}), turn2 = with({30, 31, 32, 33}), turn3 = with({40});

    // exact-state, recurrent memory (cannot truncate): snapshot after the system prefix, every later turn starts from it.
    FakeMemory memory; memory.truncates = false; Store store;
    auto first = run_turn(PrefixReuseMode::ExactState, turn1, system.size(), memory, store);
    expect(!first.restored && memory.cells == turn1, "first turn decodes the whole prompt and captures the prefix");
    expect(store.count(system) == 1, "snapshot taken exactly at the system boundary");

    auto second = run_turn(PrefixReuseMode::ExactState, turn2, system.size(), memory, store);
    expect(second.restored && second.reused == system.size(), "second turn restores the exact snapshot");
    expect(memory.cells == turn2, "second turn decodes only the remainder over the snapshot, no turn-1 leftover");

    auto third = run_turn(PrefixReuseMode::ExactState, turn3, system.size(), memory, store);
    expect(third.reused == system.size() && memory.cells == turn3, "third turn again starts fresh from the snapshot");
    expect(memory.seq_rm_calls == 0, "exact-state never called seq_rm across turns");

    // A prompt that does not start with the snapshot tokens gets no restore and empty memory before decoding.
    const Tokens other{9, 9, 9, 9, 9, 9, 9, 9, 50};
    auto miss = run_turn(PrefixReuseMode::ExactState, other, system.size(), memory, store);
    expect(!miss.restored && memory.cells == other, "a prefix mismatch never reuses leftover state");
    expect(memory.seq_rm_calls == 0, "exact-state miss still never truncates");

    // partial-kv keeps the old behaviour: the leftover of the previous turn is truncated to the common prefix.
    FakeMemory attention; Store unused;
    run_turn(PrefixReuseMode::PartialKv, turn1, system.size(), attention, unused);
    auto grown = run_turn(PrefixReuseMode::PartialKv, turn2, system.size(), attention, unused);
    expect(grown.reused == system.size() && attention.seq_rm_calls > 0, "partial-kv truncates the leftover to the common prefix");
    expect(attention.cells == turn2, "partial-kv ends with exactly the new prompt");
}
} // namespace

int main() {
    mode_and_candidate_checks();
    settle_checks();
    multi_turn_checks();
    std::puts("prefix-reuse: all checks passed");
    return 0;
}
