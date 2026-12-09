#pragma once
#include "sampling.hpp"

// Applies a grammar after the sampling chain instead of before it. The chain samples one token, and only that token is
// checked against the grammar; a rejected token is resampled with the grammar applied to every candidate. The full-vocabulary
// grammar pass therefore runs only after a rejection. Takes ownership of both samplers; fails explicitly when no candidate is valid.
Sampler grammar_after_sampling(Sampler chain, Sampler grammar);
// The grammar stage of a sampler made by grammar_after_sampling (nullptr for any other sampler). Owned by the wrapper.
llama_sampler *grammar_stage(llama_sampler *sampler);
