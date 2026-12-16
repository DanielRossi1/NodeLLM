#pragma once
#include <llama.h>
#include <memory>
#include <string>
#include <vector>

struct SamplingOptions {
    int top_k = 0;
    float min_p = 0;
    float repeat_penalty = 1;
    int repeat_last_n = 64;
    uint32_t seed = LLAMA_DEFAULT_SEED;
    int reasoning_budget = 0; // reasoning tokens before the engine closes <think>; 0 = no limit
    std::string cache_owner; // keeps the KV cache for this owner's next request; empty = clear after use
    int visual_format = 0; // internal correction only: 0 ordinary, 1 chart, 2 diagram
    bool prefilled_reasoning = false; // derived from the exact counted prompt, not a client field
    float presence_penalty = 0;  // chat-completions style, -2..2; 0 = disabled
    float frequency_penalty = 0; // chat-completions style, -2..2; 0 = disabled
    float dry_multiplier = 0;    // DRY sampler strength, 0..5; 0 = DRY not added to the chain
    float dry_base = 1.75f;      // 1..4
    int dry_allowed_length = 2;  // 1..20
    int dry_penalty_last_n = 0;  // resolved from -1 (whole context) by the JNI bridge; 0 disables
    std::string structured_grammar; // client JSON grammar body from the gateway; empty = unconstrained, at most 64 KiB
    std::string blocked_tool_opening; // SHORT turns: newline-separated call openings; each one banned only when it is exactly one token; empty = no ban
    std::vector<std::string> dry_sequence_breakers = {"\n", ":", "\"", "*"}; // up to 8 entries, each 1..16 bytes
};
using Sampler = std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)>;
Sampler make_sampler(const llama_vocab *vocab, float temperature, float top_p, const SamplingOptions &options);
