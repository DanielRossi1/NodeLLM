#pragma once
// Pure validation and parsing for sampling options; no llama symbols, so host tests can include it.
#include "sampling.hpp"
#include <cmath>
#include <stdexcept>

inline bool in_range(float value, float low, float high) { return std::isfinite(value) && value >= low && value <= high; }

// Throws the same message as make_sampler for every rejected field, so the bridge reports one error.
inline void validate_penalties(const SamplingOptions &options) {
    const bool valid = in_range(options.presence_penalty, -2, 2) && in_range(options.frequency_penalty, -2, 2) &&
        in_range(options.dry_multiplier, 0, 5) && in_range(options.dry_base, 1, 4) &&
        options.dry_allowed_length >= 1 && options.dry_allowed_length <= 20 &&
        options.dry_penalty_last_n >= 0 && options.dry_penalty_last_n <= 32768 &&
        options.dry_sequence_breakers.size() <= 8;
    if (!valid) throw std::runtime_error("Invalid sampling options");
    for (const auto &breaker : options.dry_sequence_breakers)
        // 16 characters is at most 64 UTF-8 bytes; the Kotlin side enforces the character limit.
        if (breaker.empty() || breaker.size() > 64 || breaker.find('\0') != std::string::npos)
            throw std::runtime_error("Invalid sampling options");
}

// The JNI sends breakers as NUL-terminated items; an empty item or a missing terminator is malformed.
inline std::vector<std::string> split_breakers(const std::string &encoded) {
    std::vector<std::string> items;
    std::string current;
    for (char c : encoded) {
        if (c == '\0') { items.push_back(current); current.clear(); }
        else current.push_back(c);
    }
    if (!current.empty()) throw std::runtime_error("Invalid sampling options");
    return items;
}
