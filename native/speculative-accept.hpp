#pragma once
// Walks the verify rows of one speculative batch: row i holds the distribution that predicts draft[i]. Exact rows use
// the sampler (its draw equals the draft or ends the walk); relaxed rows accept a draft the judge finds plausible.
#include "llama.h"
#include "spec-judge.hpp"
#include <cstddef>
#include <vector>

struct AcceptRule {
    VerifyPolicy policy = VerifyPolicy::Exact;
    float temperature = 0;  // the sampler's temperature (0 = greedy)
};

struct AcceptOutcome {
    size_t kept = 0;        // leading draft tokens accepted
    bool pending = false;   // a token drawn at row `kept` replaces the first rejected draft
    llama_token token = 0;  // that drawn token (valid when pending)
    size_t relaxed = 0;     // accepted by the judge without the sampler's draw
};

AcceptOutcome accept_draft(llama_sampler *sampler, llama_context *context, const llama_vocab *vocab,
                           const std::vector<llama_token> &draft, AcceptRule rule);
