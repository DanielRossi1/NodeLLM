#pragma once
// Pure generation request: the JNI reader fills it from NativeGenerateRequest; no JNI or engine state here.
#include "sampling-options.hpp"
#include <algorithm>
#include <cstdint>
#include <stdexcept>
#include <string>
#include <vector>

struct GenerateRequest {
    int maximum_tokens = 1;
    float temperature = 0;
    float top_p = 1;
    std::string tools = "[]";
    bool thinking = true;
    bool prefill_only = false; // warm-up: decode and save the stable prefix, then stop (no sampling)
    size_t prefill_until = 0; // warm-up chunk: the prefix ends at this many tokens (0: the whole stable prefix), see prefix-progress.hpp
    int64_t seed = -1; // -1 selects the llama default seed; otherwise 0..4294967294
    SamplingOptions sampling;
    int settled_index = -1; // message of the prompt whose next-turn rendering is [settled_turn] (-1: none), see step-checkpoint.hpp
    std::string settled_turn;
    std::vector<std::string> images; // prepared PNG files of the turn, in the order of the image markers (image-parts.hpp)
};

/** DRY window: -1 = the whole context; every window is capped at min(context, kDryWindowCap) since the sampler's cost
 * grows with it; 0 stays off. Values outside [-1, 32768] are rejected before the clamp. */
constexpr int kDryWindowCap = 2048;

/** Resolves the DRY window (see above), rejects every option outside the native contract and maps the seed. */
inline void prepare_generate_request(GenerateRequest &request, int context_size) {
    auto &options = request.sampling;
    if (request.images.size() > 8) throw std::runtime_error("At most 8 images per request");
    if (options.dry_penalty_last_n < -1 || options.dry_penalty_last_n > 32768) throw std::runtime_error("Invalid sampling options");
    if (options.dry_penalty_last_n != 0) {
        const int window = options.dry_penalty_last_n < 0 ? context_size : options.dry_penalty_last_n;
        options.dry_penalty_last_n = std::max(0, std::min({window, context_size, kDryWindowCap}));
    }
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
