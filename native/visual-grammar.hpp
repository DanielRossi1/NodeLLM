#pragma once
#include "sampling.hpp"

// Internal job format: 0 = ordinary output, 1 = chart, 2 = diagram. Never accepts a supplied grammar.
std::string visual_grammar(int format, bool prefilled_reasoning);
Sampler make_visual_grammar(const llama_vocab *vocab, int format, bool prefilled_reasoning);
