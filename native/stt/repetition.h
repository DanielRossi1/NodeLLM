// Pure repetition detector for the short-clip fast path (header only, unit tested by repetition_test.cpp).
// A decoder that is not told where the speech ends (reduced encoder window, no timestamps) can loop on the last words, which
// stock whisper's temperature fallback does not always catch. The caller re-decodes such a clip with the full window.
#ifndef NODELLM_STT_REPETITION_H
#define NODELLM_STT_REPETITION_H
#include <cstddef>
#include <string>
#include <vector>

namespace stt_window {
// Words of [text]: runs of ASCII letters and digits and of non-ASCII bytes (UTF-8 letters), compared ASCII-lowercased; every
// other byte (spaces, punctuation, apostrophes) separates words.
inline std::vector<std::string> splitWords(const std::string& text) {
    std::vector<std::string> words;
    std::string current;
    for (unsigned char c : text) {
        const bool keep = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c >= 0x80;
        if (keep) current.push_back((c >= 'A' && c <= 'Z') ? static_cast<char>(c + 32) : static_cast<char>(c));
        else if (!current.empty()) { words.push_back(current); current.clear(); }
    }
    if (!current.empty()) words.push_back(current);
    return words;
}

// True when [text] carries the signature of a decoder loop. Two shapes qualify:
//  - a block of one or more words repeated three or more times in a row anywhere ("buongiorno buongiorno buongiorno");
//  - a block of three or more words repeated twice in a row that runs to the end of the text, the second copy possibly cut short
//    ("a b c a b c", "a b c a b c a b"): a decoder without an end marker keeps going until it is stopped.
// A short legitimate repeat ("si si", "no no", "ciao ciao", "uno due uno due") is not flagged: it would cost a needless
// full-window re-decode on every such utterance. The cost of a miss is a looped transcript the caller can still cut by length.
inline bool hasRepeatedBlock(const std::string& text) {
    const std::vector<std::string> words = splitWords(text);
    const size_t n = words.size();
    auto same = [&](size_t a, size_t b, size_t length) {
        for (size_t i = 0; i < length; i++) if (words[a + i] != words[b + i]) return false;
        return true;
    };
    for (size_t block = 1; block * 3 <= n; block++)
        for (size_t start = 0; start + block * 3 <= n; start++)
            if (same(start, start + block, block) && same(start + block, start + block * 2, block)) return true;
    for (size_t block = 3; block * 2 <= n; block++)
        for (size_t start = 0; start + block * 2 <= n; start++) {
            if (!same(start, start + block, block)) continue;
            const size_t tail = n - (start + block * 2); // words after the two copies; they must be the start of one more copy
            if (tail < block && same(start, start + block * 2, tail)) return true;
        }
    return false;
}
}
#endif
