#pragma once
// Vocabulary tables for character-prefix drafts (grammar-drafter.hpp): the one-byte printable tokens the grammar walk
// tests, and the text of every ordinary token, hashed and sorted, to find the longest token spelling a forced run.
// Built once per vocabulary and cached. A hash collision can only pick a wrong draft (speed), never a wrong token:
// every draft is verified by the real sampler.
#include "llama.h"
#include <cstdint>
#include <string>
#include <utility>
#include <vector>

struct GrammarVocab {
    std::vector<std::pair<char, llama_token>> single;       // one-byte printable tokens: the walk's candidates
    std::vector<std::pair<uint64_t, llama_token>> by_text;  // (hash of token text, token), sorted by hash
    // Longest token whose text is a prefix of `text` (up to 24 bytes); -1 when none.
    llama_token longest_prefix(const std::string &text) const;
};

const GrammarVocab &grammar_vocab(const llama_vocab *vocab);
