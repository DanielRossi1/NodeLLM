#pragma once
#include "prompt-segments.hpp"
#include <functional>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

// Sentinels live in the private use area: U+E000 opens and U+E001 closes. Inputs are stripped of both (strip_reserved).
inline constexpr std::string_view kSentinelOpen = "\xEE\x80\x80";
inline constexpr std::string_view kSentinelClose = "\xEE\x80\x81";

/** Edge whitespace of a message: a template may trim it, so the sentinel keeps it outside its frame. */
struct EdgeSpace { std::string lead, core, trail; };

inline EdgeSpace split_edge_space(const std::string &text) {
    const auto space = [](char c) { return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\v' || c == '\f'; };
    size_t first = 0, last = text.size();
    while (first < last && space(text[first])) ++first;
    while (last > first && space(text[last - 1])) --last;
    return {text.substr(0, first), text.substr(first, last - first), text.substr(last)};
}

/** A prefix that no template, role, tool schema or content contains, so every occurrence in a render is ours. */
inline std::string sentinel_prefix(const std::vector<const std::vector<std::string> *> &groups) {
    for (size_t nonce = 0;; ++nonce) {
        std::string prefix = std::string(kSentinelOpen) + "nodellm" + std::to_string(nonce) + ":";
        bool taken = false;
        for (const auto *group : groups) {
            for (const auto &text : *group) taken = taken || text.find(prefix) != std::string::npos;
        }
        if (!taken) return prefix;
    }
}

/**
 * Splits a render at its sentinels: trusted text stays trusted, each sentinel becomes its untrusted content.
 * Returns nothing when a sentinel is malformed or names a trusted message, so the caller must not use the split.
 */
inline std::optional<std::vector<PromptPiece>> split_sentinels(const std::string &text, const std::string &prefix,
        const std::vector<std::string> &contents, const std::function<bool(size_t)> &untrusted) {
    std::vector<PromptPiece> pieces;
    size_t position = 0;
    for (size_t at = text.find(prefix); at != std::string::npos; at = text.find(prefix, position)) {
        if (at > position) pieces.push_back({text.substr(position, at - position), true});
        const size_t digits = at + prefix.size();
        const size_t close = text.find(kSentinelClose, digits);
        if (close == std::string::npos || close == digits || close - digits > 9) return std::nullopt;
        size_t index = 0;
        for (size_t i = digits; i < close; ++i) {
            if (text[i] < '0' || text[i] > '9') return std::nullopt;
            index = index * 10 + static_cast<size_t>(text[i] - '0');
        }
        if (index >= contents.size() || !untrusted(index)) return std::nullopt;
        pieces.push_back({contents[index], false});
        position = close + kSentinelClose.size();
    }
    if (position < text.size()) pieces.push_back({text.substr(position), true});
    return pieces;
}
