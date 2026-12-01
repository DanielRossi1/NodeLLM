#pragma once
// Pure generation request: the JNI reader fills it from NativeGenerateRequest; no JNI or engine state here.
#include "sampling-options.hpp"
#include <cstdint>
#include <stdexcept>
#include <string>

struct GenerateRequest {
    int maximum_tokens = 1;
    float temperature = 0;
    float top_p = 1;
    std::string tools = "[]";
    bool thinking = true;
    bool prefill_only = false; // warm-up: decode and save the stable prefix, then stop (no sampling)
    int64_t seed = -1; // -1 selects the llama default seed; otherwise 0..4294967294
    SamplingOptions sampling;
};

/** Resolves the DRY window (-1 = whole context), rejects every option outside the native contract and maps the seed. */
inline void prepare_generate_request(GenerateRequest &request, int context_size) {
    auto &options = request.sampling;
    if (options.dry_penalty_last_n < 0) options.dry_penalty_last_n = context_size;
    if (request.seed < -1 || request.seed > 4294967294LL) throw std::runtime_error("Invalid seed");
    if (options.reasoning_budget < 0) throw std::runtime_error("Invalid reasoning budget");
    if (options.cache_owner.size() > 128) throw std::runtime_error("Invalid cache owner");
    if (options.visual_format < 0 || options.visual_format > 2) throw std::runtime_error("Invalid internal visual format");
    if (options.structured_grammar.size() > 65536) throw std::runtime_error("Structured output grammar exceeds 64 KiB");
    if (options.visual_format != 0 && !options.structured_grammar.empty()) throw std::runtime_error("Conflicting output grammars");
    if (options.blocked_tool_opening.size() > 64) throw std::runtime_error("Tool call opening exceeds 64 bytes");
    validate_penalties(options);
    options.seed = request.seed == -1 ? LLAMA_DEFAULT_SEED : static_cast<uint32_t>(request.seed);
}
