#pragma once
// Prefill of one generation request: the tokens after the reused context, split at the step checkpoint (step-checkpoint.hpp)
// and at the stable system prefix. Returns where the pass stopped, like run_prefill_batches.
#include "engine.hpp"
#include "prefill-batches.hpp"
#include <functional>

PrefillPass prefill_prompt(Engine &engine, llama_context *context, const std::vector<llama_token> &tokens, size_t reused, size_t end,
                           size_t chunk, const PrefixPlan &prefix, const StepRequest &step, const std::function<bool()> &cancelled);
