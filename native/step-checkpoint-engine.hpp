#pragma once
// Llama side of the per-step checkpoint (step-checkpoint.hpp): keeps the latest prompt state of an exact-state model.
#include <llama.h>
#include <cstddef>
#include <string>
#include <vector>

struct Engine;

/** What a generation request needs to plan its step checkpoint; the vectors are owned by the caller. */
struct StepRequest {
    const std::string &owner;
    const std::vector<std::string> &roles;
    const std::vector<std::string> &contents;
    const std::string &tools;
    bool thinking;
    bool prefill_only;
};

/** Restores the checkpoint when its tokens prefix [tokens]; returns the tokens reused, 0 when nothing was restored. */
size_t restore_step_checkpoint(Engine &engine, llama_context *context, const std::string &owner, const std::vector<llama_token> &tokens);
/** Token count at which the state of this step is taken (before its answer), or 0 with a logged reason when none is kept. */
size_t step_checkpoint_boundary(Engine &engine, const StepRequest &step, const std::vector<llama_token> &tokens, size_t reused);
/** Keeps the state of the first [count] tokens (all of them are in the context now) when it fits the cap; logs one line.
 *  [reused] is the number of tokens restored at the start of the step; the line reports prefill = tokens.size() - reused. */
void save_step_checkpoint(Engine &engine, llama_context *context, const std::string &owner, const std::vector<llama_token> &tokens,
                          size_t count, size_t reused);
