#pragma once
// Prefix snapshots of one loaded model: RAM first, then the app's prompt-cache directory. See docs/prompt-cache.md.
#include "prefix-restore.hpp"
#include "prefix-reuse-mode.hpp"
#include "prefix-snapshot.hpp"
#include "prefix-snapshot-memory.hpp"
#include <llama.h>
#include <cstdint>
#include <string>
#include <vector>

struct Engine;

/** Owner, KV format, context and batch sizes: a saved state is only reused by the same owner and runtime configuration. */
std::string prefix_key(const Engine &engine, const std::string &owner);

struct PrefixCache {
    PrefixSnapshotStore memory{kPrefixMemoryBytes};
    std::string directory; // empty: no disk copies
    std::string model_tag; // hex tag of the model, part of every file name (set with the directory)
    AvailableMemoryReader available_memory = read_available_memory; // the save guard (prefix-snapshot-memory.hpp)
    int64_t memory_hits = 0, disk_hits = 0, misses = 0, disk_saves = 0;
};


/** Tokens shared by the system message alone and by the whole prompt; 0 when there is no usable system prefix. */
size_t system_prefix_tokens(Engine &engine, const std::vector<std::string> &roles, const std::vector<std::string> &contents,
                            const std::string &tools, bool thinking, const std::vector<llama_token> &tokens);
/** partial-kv for attention-only models; exact-state for recurrent or hybrid ones (see prefix-reuse-mode.hpp). */
PrefixReuseMode prefix_reuse_mode(const Engine &engine);
/** Settles the request memory for [mode] (see settle_turn_memory); exact-state never truncates. */
size_t settle_request_memory(PrefixReuseMode mode, llama_memory_t memory, size_t reused);
/** False when [boundary] tokens cannot be copied and restored exactly: sliding-window eviction inside the prefix. */
bool snapshot_allowed(const Engine &engine, size_t boundary);
/** What this request does with its stable prefix: [reused] tokens are already in the context; [capture] means the
 *  first [boundary] tokens are decoded now and then saved. */
struct PrefixPlan { size_t boundary = 0; bool capture = false; size_t reused = 0; PrefixSource source = PrefixSource::None; std::string disk_issue; };
/** Restores the stable prefix from RAM or disk when a copy exists; otherwise asks for it to be captured. Owner-less
 *  requests (probes) and prefixes already in the context get no plan. Leaves the context empty on a miss. A nonzero [until]
 *  ends the prefix at that many tokens (a warm-up chunk, see prefix-progress.hpp); a restore then takes the longest saved copy
 *  below it, so an interrupted warm-up resumes from the last one. */
PrefixPlan plan_prefix(Engine &engine, llama_context *context, const std::string &owner,
                       const std::vector<std::string> &roles, const std::vector<std::string> &contents,
                       const std::string &tools, bool thinking, const std::vector<llama_token> &tokens, size_t reused, size_t until);
