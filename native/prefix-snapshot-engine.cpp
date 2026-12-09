#include "prefix-snapshot-engine.hpp"
#include "prefix-boundary.hpp"
#include "engine.hpp"
#include "prefix-snapshot-file.hpp"
#include "prefix-snapshot-llama.hpp"
#include "step-checkpoint-engine.hpp"
#include "llama-log.hpp"
#include "kv-clear.hpp"
#include "prompt-tokens.hpp"
#include <algorithm>
#include <stdexcept>
#include <utility>

// Owner, KV format, context and batch sizes: the state is only valid for the same runtime configuration.
std::string prefix_key(const Engine &engine, const std::string &owner) {
    return owner + "|" + std::to_string(engine.kv.type_k) + "/" + std::to_string(engine.kv.type_v) + "/" + (engine.kv.flash ? "f" : "u") + "|" + std::to_string(engine.context_size) + "|" +
           std::to_string(engine.batch_size) + "|" + std::to_string(engine.micro_batch_size);
}

namespace {
std::vector<int32_t> leading(const std::vector<llama_token> &tokens, size_t count) {
    return std::vector<int32_t>(tokens.begin(), tokens.begin() + static_cast<std::ptrdiff_t>(count));
}
} // namespace

size_t system_prefix_tokens(Engine &engine, const std::vector<std::string> &roles, const std::vector<std::string> &contents,
                            const std::string &tools, bool thinking, const std::vector<llama_token> &tokens) {
    if (roles.empty() || contents.empty() || roles[0] != "system") return 0; // fixed-system templates render no system message
    const prefix_boundary::Render<llama_token> render = [&engine, &tools, thinking](const std::vector<std::string> &roles_in,
            const std::vector<std::string> &contents_in) {
        return measure_prompt(engine, roles_in, contents_in, tools, thinking).tokens;
    };
    return prefix_boundary::system_prefix_length<llama_token>(render, contents[0], tokens, kMinimumPrefixTokens);
}

PrefixReuseMode prefix_reuse_mode(const Engine &engine) {
    const auto *model = engine.model.get();
    return prefix_reuse_mode_for(llama_model_is_recurrent(model) || llama_model_is_hybrid(model));
}

size_t settle_request_memory(PrefixReuseMode mode, llama_memory_t memory, size_t reused) {
    struct LlamaMemory {
        llama_memory_t memory; bool zero;
        bool seq_rm(size_t from) { return llama_memory_seq_rm(memory, 0, static_cast<llama_pos>(from), -1); }
        void clear() { llama_memory_clear(memory, zero); } // clean reset: zeroing only for recurrent state (kv-clear.hpp)
    } adapter{memory, mode == PrefixReuseMode::ExactState};
    return settle_turn_memory(mode, reused, adapter);
}

bool snapshot_allowed(const Engine &engine, size_t boundary) {
    const int32_t window = llama_model_n_swa(engine.model.get());
    return window <= 0 || boundary <= static_cast<size_t>(window); // inside the window nothing has been evicted
}

namespace {
// Clears nothing up front: a miss keeps the KV tokens the request already reuses (see restore_first in prefix-restore.hpp).
RestoreResult restore_prefix(Engine &engine, llama_context *context, const std::string &owner,
                             const std::vector<llama_token> &tokens, size_t boundary, size_t reused) {
    auto &cache = engine.prefix;
    const auto result = restore_prefix_copies(cache.memory, context, cache.directory, cache.model_tag, prefix_key(engine, owner),
                                              tokens, boundary, reused);
    if (result.source == PrefixSource::Memory) ++cache.memory_hits;
    else if (result.source == PrefixSource::Disk) ++cache.disk_hits;
    else ++cache.misses;
    return result;
}
} // namespace

namespace {
PrefixPlan plan_stable_prefix(Engine &engine, llama_context *context, const std::string &owner,
                              const std::vector<std::string> &roles, const std::vector<std::string> &contents,
                              const std::string &tools, bool thinking, const std::vector<llama_token> &tokens, size_t reused) {
    PrefixPlan plan;
    plan.reused = reused;
    if (owner.empty()) return plan;
    plan.boundary = system_prefix_tokens(engine, roles, contents, tools, thinking, tokens);
    if (plan.boundary <= reused || !snapshot_allowed(engine, plan.boundary)) return plan;
    const auto restored = restore_prefix(engine, context, owner, tokens, plan.boundary, reused);
    plan.source = restored.source;
    plan.reused = restored.reused;
    plan.disk_issue = restored.disk_issue;
    plan.capture = plan.source == PrefixSource::None;
    return plan;
}

// One line per request that has an owner, so the mode in use is visible in the native log (and logcat).
std::string prefix_reuse_line(PrefixReuseMode mode, const PrefixPlan &plan) {
    const char *source = plan.source == PrefixSource::Memory ? "ram" : plan.source == PrefixSource::Disk ? "disk"
                       : plan.capture ? "built" : "none";
    return std::string("Prefix reuse mode=") + prefix_reuse_mode_name(mode) + " source=" + source +
           " boundary=" + std::to_string(plan.boundary) + " reused=" + std::to_string(plan.reused);
}
} // namespace

PrefixPlan plan_prefix(Engine &engine, llama_context *context, const std::string &owner,
                       const std::vector<std::string> &roles, const std::vector<std::string> &contents,
                       const std::string &tools, bool thinking, const std::vector<llama_token> &tokens, size_t reused) {
    if (const size_t step = restore_step_checkpoint(engine, context, owner, tokens)) reused = step; // exact-state only
    const auto plan = plan_stable_prefix(engine, context, owner, roles, contents, tools, thinking, tokens, reused);
    if (!plan.disk_issue.empty()) record_native_log("Prefix snapshot on disk ignored: " + plan.disk_issue);
    if (!owner.empty()) record_native_log(prefix_reuse_line(prefix_reuse_mode(engine), plan));
    return plan;
}

void save_prefix(Engine &engine, llama_context *context, const std::string &owner,
                 const std::vector<llama_token> &tokens, size_t boundary) {
    auto &cache = engine.prefix;
    const std::string key = prefix_key(engine, owner);
    const auto prefix = leading(tokens, boundary);
    if (!cache.directory.empty()) { // disk tier: serialized straight into the mapped file, the page cache is the RAM tier
        const auto path = prefix_file_path(cache.directory, cache.model_tag, key, prefix);
        if (const size_t written = save_sequence_file(context, path, key, prefix)) {
            ++cache.disk_saves;
            prune_prefix_files(cache.directory, kPrefixDiskBytes, path);
            record_native_log(prefix_save_line_mapped(prefix.size(), written));
            return;
        }
        record_native_log("Prefix snapshot disk write failed: " + path);
    }
    PrefixSnapshot snapshot{key, prefix, capture_sequence(context)}; // no disk (or it failed): bounded RAM copy
    if (snapshot.state.empty()) { record_native_log("Prefix snapshot not saved: the context exported no state"); return; }
    const size_t bytes = snapshot.state.size();
    const bool in_ram = cache.memory.put(std::move(snapshot));
    record_native_log(prefix_save_line(prefix.size(), bytes, in_ram, false, kPrefixMemoryBytes));
}
