#pragma once
#include "sampling.hpp"

// Client JSON grammar body (defines `answer`, see gateway JsonGrammar) wrapped for generation: an optional reasoning
// block is accepted first, so the answer grammar applies only after reasoning. `prefilled` means the prompt already
// opened <think>.
std::string structured_grammar_text(const std::string &body, bool prefilled);
Sampler make_structured_grammar(const llama_vocab *vocab, const std::string &body, bool prefilled);
