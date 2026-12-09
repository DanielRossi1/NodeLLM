#pragma once
// Splits a rendered prompt at the image marker (U+E010) into text parts and image slots for mtmd. Pure: no llama or mtmd types.
// Trusted text keeps special-token parsing; untrusted text is cut at user-defined markers and never parsed, exactly like
// encode_pieces (prompt-segments.hpp). The marker count must equal the number of images, so text can neither hide nor add one.
#include "prompt-segments.hpp"
#include <cstddef>
#include <stdexcept>
#include <string>
#include <string_view>
#include <vector>

inline constexpr std::string_view kImageMarker = "\xEE\x80\x90";

struct PromptPart { std::string text; bool parse_special = false; bool image = false; };

inline std::vector<PromptPart> split_image_parts(const std::vector<PromptPiece> &pieces, const std::vector<std::string> &user_defined,
                                                 size_t image_count) {
    std::vector<PromptPart> parts;
    size_t images = 0;
    const auto text = [&](std::string_view value, bool trusted) {
        if (value.empty()) return;
        if (trusted) { parts.push_back({std::string(value), true, false}); return; }
        size_t start = 0;
        for (const size_t cut : marker_cuts(value, user_defined)) {
            if (cut > start) parts.push_back({std::string(value.substr(start, cut - start)), false, false});
            start = cut;
        }
        if (start < value.size()) parts.push_back({std::string(value.substr(start)), false, false});
    };
    for (const auto &piece : pieces) {
        std::string_view rest = piece.text;
        for (size_t at = rest.find(kImageMarker); at != std::string_view::npos; at = rest.find(kImageMarker)) {
            text(rest.substr(0, at), piece.trusted);
            parts.push_back({std::string(), false, true});
            ++images;
            rest.remove_prefix(at + kImageMarker.size());
        }
        text(rest, piece.trusted);
    }
    if (images != image_count) throw std::runtime_error("The image markers of the prompt do not match the attached images");
    return parts;
}

/** Explicit image-token ceiling, checked after tokenization and before any encode (batch_max_tokens is not a hard limit). */
inline void check_image_tokens(size_t tokens, size_t limit) {
    if (limit > 0 && tokens > limit)
        throw std::runtime_error("The image needs " + std::to_string(tokens) + " tokens; the limit is " + std::to_string(limit));
}
