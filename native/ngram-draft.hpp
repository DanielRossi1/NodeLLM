#pragma once
// Prompt-lookup drafts for speculative decoding: the longest recent suffix (ngram_max down to ngram_min tokens) that
// occurred earlier in the history proposes the tokens that followed it. No model, no extra memory reads.
#include "llama.h"
#include <vector>

struct NgramDraftConfig {
    int ngram_min = 2;
    int ngram_max = 4;
    int max_draft = 3;
};

// Draft tokens that followed the most recent earlier occurrence of the history's suffix; empty when nothing matches.
std::vector<llama_token> ngram_draft(const std::vector<llama_token> &history, const NgramDraftConfig &config);
