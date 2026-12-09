#pragma once
// One speculative draft. Without a structured grammar it is exactly DraftSelector::propose. With one, the grammar-forced
// run (grammar-drafter.hpp) comes first and the selector continues after it, so the draft is at most `cap` tokens.
#include "draft-selector.hpp"
#include "llama.h"
#include <vector>

std::vector<llama_token> speculative_draft(llama_sampler *sampler, const llama_vocab *vocab, DraftSelector &selector,
                                           const std::vector<llama_token> &fed, llama_token first, int cap);
