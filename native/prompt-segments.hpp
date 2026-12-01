#pragma once
#include <algorithm>
#include <cstddef>
#include <stdexcept>
#include <string>
#include <string_view>
#include <vector>

/**
 * A part of a rendered prompt. Trusted parts are template text or node-generated text and may contain control tokens.
 * Untrusted parts carry client, user, tool, document or skill text and are tokenized without special parsing.
 */
struct PromptPiece { std::string text; bool trusted; };

/** [fallback] is true when the sentinel check failed and control markers were neutralized (run diagnostics). */
struct PromptRender { std::string text; std::vector<PromptPiece> pieces; bool fallback = false; };

/**
 * Vocabulary texts the tokenizer may turn into single tokens. [user_defined] markers are split out of ANY text, even with
 * special parsing off (llama.cpp always partitions USER_DEFINED tokens); [all] adds CONTROL markers, which only special
 * parsing recognises. One-character texts are excluded: they cannot be split and are not structural markers.
 */
struct PromptControls { std::vector<std::string> user_defined; std::vector<std::string> all; };

/** Length of the UTF-8 sequence that starts with [lead]; 1 for malformed bytes so that cutting always advances. */
inline size_t utf8_lead_length(unsigned char lead) {
    if (lead < 0x80) return 1;
    if ((lead >> 5) == 0x6) return 2;
    if ((lead >> 4) == 0xE) return 3;
    if ((lead >> 3) == 0x1E) return 4;
    return 1;
}

/** True when a marker has more than one character, so a cut inside it prevents a whole match. */
inline bool splittable_marker(std::string_view marker) {
    return !marker.empty() && marker.size() > utf8_lead_length(static_cast<unsigned char>(marker[0]));
}

/**
 * Offsets just after the first character of every marker occurrence. Cutting there leaves no fragment that contains a
 * whole marker: every marker is at least two characters and each occurrence is broken right after its first character.
 */
inline std::vector<size_t> marker_cuts(std::string_view text, const std::vector<std::string> &markers) {
    std::vector<size_t> cuts;
    for (const auto &marker : markers) {
        if (!splittable_marker(marker)) continue;
        const size_t lead = utf8_lead_length(static_cast<unsigned char>(marker[0]));
        for (size_t at = text.find(marker); at != std::string_view::npos; at = text.find(marker, at + 1)) {
            cuts.push_back(at + lead);
        }
    }
    std::sort(cuts.begin(), cuts.end());
    cuts.erase(std::unique(cuts.begin(), cuts.end()), cuts.end());
    return cuts;
}

/** Fallback only: inserts an invisible character at every cut so that no marker survives as a token. Changes the text. */
inline std::string neutralize_markers(std::string_view text, const std::vector<std::string> &markers) {
    static const std::string_view candidates[] = {"\xE2\x80\x8B", "\xE2\x81\xA0", "\xEF\xBB\xBF"}; // ZWSP, WJ, BOM
    std::string_view neutral;
    for (const auto candidate : candidates) {
        const bool clashes = std::any_of(markers.begin(), markers.end(), [&](const std::string &marker) {
            return marker.find(candidate) != std::string::npos;
        });
        if (!clashes) { neutral = candidate; break; }
    }
    if (neutral.empty()) throw std::runtime_error("No neutral character available for control markers");
    std::string output;
    size_t start = 0;
    for (const size_t cut : marker_cuts(text, markers)) {
        output.append(text.substr(start, cut - start));
        output.append(neutral);
        start = cut;
    }
    output.append(text.substr(start));
    return output;
}

/**
 * Tokenizes [pieces] in order. [encode] receives (text, parse_special, add_special) and returns the tokens of that text.
 * Trusted text is parsed with special tokens; untrusted text is cut at marker boundaries and each fragment is parsed
 * without special tokens. Only the first non-empty call adds the special tokens of the start of the sequence.
 */
template <typename Token, typename Encode>
std::vector<Token> encode_pieces(const std::vector<PromptPiece> &pieces, const std::vector<std::string> &user_defined,
                                 Encode &&encode) {
    std::vector<Token> tokens;
    bool first = true;
    const auto add = [&](std::string_view text, bool parse_special) {
        if (text.empty()) return;
        const auto part = encode(text, parse_special, first);
        first = false;
        tokens.insert(tokens.end(), part.begin(), part.end());
    };
    for (const auto &piece : pieces) {
        const std::string_view text = piece.text;
        if (piece.trusted) { add(text, true); continue; }
        size_t start = 0;
        for (const size_t cut : marker_cuts(text, user_defined)) {
            add(text.substr(start, cut - start), false);
            start = cut;
        }
        add(text.substr(start), false);
    }
    return tokens;
}
