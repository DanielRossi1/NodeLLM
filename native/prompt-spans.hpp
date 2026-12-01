#pragma once
#include "prompt-segments.hpp"
#include <string>
#include <string_view>
#include <vector>

// Reserved private-use code points (U+E000..U+E003). Sentinels use U+E000/U+E001; spans use U+E002/U+E003 to frame
// untrusted text inside the trusted system message (see android NativePrompt.kt). Inputs must never carry them.
inline constexpr std::string_view kSpanOpen = "\xEE\x80\x82";
inline constexpr std::string_view kSpanClose = "\xEE\x80\x83";

/** Removes U+E000 and U+E001 always, and U+E002/U+E003 unless [keep_spans]: no input can forge a sentinel or a span. */
inline std::string strip_reserved(std::string_view text, bool keep_spans) {
    std::string out;
    out.reserve(text.size());
    for (size_t i = 0; i < text.size(); ++i) {
        if (i + 2 < text.size() && text[i] == '\xEE' && text[i + 1] == '\x80') {
            const auto last = static_cast<unsigned char>(text[i + 2]);
            if (last >= 0x80 && last <= 0x83 && (last < 0x82 || !keep_spans)) { i += 2; continue; }
        }
        out.push_back(text[i]);
    }
    return out;
}

/** Removes the span frames U+E002 and U+E003 from a text, keeping its other bytes. */
inline std::string remove_span_frames(std::string_view text) {
    std::string out;
    out.reserve(text.size());
    for (size_t i = 0; i < text.size(); ++i) {
        if (text.substr(i, kSpanOpen.size()) == kSpanOpen || text.substr(i, kSpanClose.size()) == kSpanClose) {
            i += 2;
            continue;
        }
        out.push_back(text[i]);
    }
    return out;
}

/**
 * Splits a trusted text at span frames: text between U+E002 and U+E003 is untrusted, the rest stays trusted. An unclosed
 * span runs to the end of the text. Frames are removed from every piece.
 */
inline std::vector<PromptPiece> split_spans(std::string_view text) {
    std::vector<PromptPiece> pieces;
    const auto add = [&pieces](std::string_view part, bool trusted) {
        auto clean = remove_span_frames(part);
        if (!clean.empty()) pieces.push_back({std::move(clean), trusted});
    };
    size_t position = 0;
    for (size_t open = text.find(kSpanOpen); open != std::string_view::npos; open = text.find(kSpanOpen, position)) {
        add(text.substr(position, open - position), true);
        const size_t body = open + kSpanOpen.size();
        size_t close = text.find(kSpanClose, body);
        if (close == std::string_view::npos) close = text.size();
        add(text.substr(body, close - body), false);
        position = close == text.size() ? text.size() : close + kSpanClose.size();
    }
    add(text.substr(position), true);
    return pieces;
}

/** Applies [split_spans] to every trusted piece; untrusted pieces pass through unchanged. */
inline std::vector<PromptPiece> expand_spans(const std::vector<PromptPiece> &pieces) {
    std::vector<PromptPiece> expanded;
    for (const auto &piece : pieces) {
        if (!piece.trusted) { expanded.push_back(piece); continue; }
        auto parts = split_spans(piece.text);
        expanded.insert(expanded.end(), parts.begin(), parts.end());
    }
    return expanded;
}
