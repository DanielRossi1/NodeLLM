#pragma once
// Character-prefix drafts for structured output. When the grammar admits exactly one more one-byte character, that
// character is forced; the longest vocabulary token spelling the forced characters is drafted, and the walk continues
// from its end, up to `cap` tokens. Only the grammar stage is consulted (no full-vocabulary mask per position).
// Proposals only: the speculative decoder verifies each token with the real sampler (speculative-accept.hpp).
#include "grammar-vocab.hpp"
#include "llama.h"
#include <vector>

// Forced tokens after the grammar state `grammar`, which is not modified. Each drafted token spells at least two forced
// characters; the list is empty when the grammar does not force two characters at the next position.
std::vector<llama_token> grammar_forced_run(llama_sampler *grammar, const GrammarVocab &table, int cap);
