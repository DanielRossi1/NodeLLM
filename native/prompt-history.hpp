#pragma once
#include <string>
#include <string_view>

/**
 * Reasoning is kept in the node transcript but not sent back in the prompt. Chat templates branch on
 * "<think>" / "</think>" inside assistant content, so a history with reasoning renders differently from the
 * sentinel render that hides the content: that mismatch used to disable segmentation. Removes everything up to the
 * last "</think>" (a block the model closed), then any remaining tag. Deterministic, so cached prefixes stay equal.
 */
inline std::string strip_reasoning(std::string text) {
    constexpr std::string_view close = "</think>", open = "<think>";
    const auto last_close = text.rfind(close);
    if (last_close != std::string::npos) {
        text.erase(0, last_close + close.size());
        size_t start = 0;
        while (start < text.size() && text[start] == '\n') ++start;
        text.erase(0, start);
    }
    for (const auto tag : {open, close}) {
        for (auto at = text.find(tag); at != std::string::npos; at = text.find(tag, at)) text.erase(at, tag.size());
    }
    return text;
}
