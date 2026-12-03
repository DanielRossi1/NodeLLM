#pragma once
// A draft source bound to one target context (e.g. the MTP head, mtp-draft.hpp). It sees every successful decode of
// that context through decode_metered (decode-meter.cpp), so it can mirror the target's history, and it proposes
// tokens for the speculative decoder (speculative-decoder.hpp). Header-only registry: no extra translation unit to link.
#include "llama.h"
#include <algorithm>
#include <mutex>
#include <utility>
#include <vector>

class ContextDrafter {
public:
    virtual ~ContextDrafter() = default;
    // After each successful decode of the target context, with the batch that was decoded (single sequence 0).
    virtual void decoded(const llama_batch &batch) = 0;
    // Up to `count` tokens expected after `last`, which was sampled but not yet decoded at the target's next position.
    // Empty when nothing can be proposed. Never decodes into the target context.
    virtual std::vector<llama_token> draft(llama_token last, int count) = 0;
    // Cost of one proposed token in plain target steps; 0 = unknown (the selector then uses its configured estimate).
    virtual float step_cost() const { return 0.0f; }
    // Same, but stops extending the chain once the product of the per-token confidences falls below `min_chain`
    // (the first token is always proposed). `confidence` receives one estimate per proposed token when the source
    // has one; the default has none and proposes the whole chain.
    virtual std::vector<llama_token> draft_gated(llama_token last, int count, float min_chain, std::vector<float> &confidence) {
        (void)min_chain;
        confidence.clear();
        return draft(last, count);
    }
};

namespace context_drafters {
struct Registry {
    std::mutex lock;
    std::vector<std::pair<const llama_context *, ContextDrafter *>> entries;
};
inline Registry &registry() {
    static Registry instance;
    return instance;
}
}  // namespace context_drafters

// Binds `drafter` to `context`, replacing any earlier one; nullptr removes the binding.
inline void attach_drafter(const llama_context *context, ContextDrafter *drafter) {
    auto &registry = context_drafters::registry();
    std::lock_guard<std::mutex> guard(registry.lock);
    auto &entries = registry.entries;
    entries.erase(std::remove_if(entries.begin(), entries.end(), [&](const auto &entry) { return entry.first == context; }),
                  entries.end());
    if (drafter) entries.emplace_back(context, drafter);
}

// Removes `drafter` only if it is still the one bound to `context` (a newer binding is left alone).
inline void detach_drafter(const llama_context *context, const ContextDrafter *drafter) {
    auto &registry = context_drafters::registry();
    std::lock_guard<std::mutex> guard(registry.lock);
    auto &entries = registry.entries;
    entries.erase(std::remove_if(entries.begin(), entries.end(),
                                 [&](const auto &entry) { return entry.first == context && entry.second == drafter; }),
                  entries.end());
}

inline ContextDrafter *drafter_for(const llama_context *context) {
    auto &registry = context_drafters::registry();
    std::lock_guard<std::mutex> guard(registry.lock);
    for (const auto &entry : registry.entries)
        if (entry.first == context) return entry.second;
    return nullptr;
}
