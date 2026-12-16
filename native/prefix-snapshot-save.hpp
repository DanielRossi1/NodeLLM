#pragma once
// Writing a prefix snapshot: the disk tier first, then the bounded RAM copy. Both tiers are behind the free-memory guard
// (prefix-snapshot-memory.hpp): a save that would leave too little MemAvailable is skipped and logged, never retried here.
// Header-only so the engine file stays within its size limit; the only caller is prompt-prefill.cpp.
#include "engine.hpp"
#include "llama-log.hpp"
#include "prefix-snapshot-engine.hpp"
#include "prefix-snapshot-file.hpp"
#include "prefix-snapshot-llama.hpp"
#include "prefix-snapshot-memory.hpp"
#include <string>
#include <vector>

/** Keeps the state of the first [boundary] tokens in RAM and, when a directory is configured, on disk. False when nothing was kept. */
inline bool save_prefix(Engine &engine, llama_context *context, const std::string &owner,
                        const std::vector<llama_token> &tokens, size_t boundary) {
    auto &cache = engine.prefix;
    const std::string key = prefix_key(engine, owner);
    const std::vector<int32_t> prefix(tokens.begin(), tokens.begin() + static_cast<std::ptrdiff_t>(boundary));
    const size_t state_bytes = sequence_state_size(context);
    const SaveMemoryCheck memory = prefix_save_memory_check(cache.available_memory, state_bytes);
    if (!memory.allowed) { record_native_log(memory.line); return false; } // refused before anything is written or copied
    if (!cache.directory.empty()) { // disk tier: serialized straight into the mapped file, the page cache is the RAM tier
        const auto path = prefix_file_path(cache.directory, cache.model_tag, key, prefix);
        if (const size_t written = save_sequence_file(context, path, key, prefix)) {
            ++cache.disk_saves;
            const uint64_t used_before = prefix_files_bytes(cache.directory);
            const uint64_t budget = prefix_disk_budget(free_bytes_of_volume(cache.directory), used_before);
            uint64_t used = used_before; // eviction reports the bytes left after each removal; no removal keeps the scan's total
            prune_prefix_files(cache.directory, budget, path, [budget, &used](const std::string &file, uint64_t bytes, uint64_t after) {
                used = after;
                record_native_log(prefix_evict_line(file, bytes, budget, after));
            });
            record_native_log(prefix_save_line_mapped(prefix.size(), written, budget, used));
            return true;
        }
        record_native_log("Prefix snapshot disk write failed: " + path);
    }
    if (!cache.memory.fits(state_bytes, prefix.size(), key.size())) {
        record_native_log(prefix_save_line(prefix.size(), state_bytes, false, false, kPrefixMemoryBytes)); // refused before the copy
        return false;
    }
    PrefixSnapshot snapshot{key, prefix, capture_sequence(context)}; // no disk (or it failed): bounded RAM copy
    if (snapshot.state.empty()) { record_native_log("Prefix snapshot not saved: the context exported no state"); return false; }
    const size_t bytes = snapshot.state.size(); const bool in_ram = cache.memory.put(std::move(snapshot));
    record_native_log(prefix_save_line(prefix.size(), bytes, in_ram, false, kPrefixMemoryBytes));
    return in_ram;
}
