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
    int settled_index;                 // message whose next-turn rendering is [settled_turn]; -1: none (see GenerateRequest)
    const std::string &settled_turn;
};

/** Restores the step or turn checkpoint that reuses most of [tokens] (exact prefix only); returns the tokens reused, 0 when nothing was restored. */
size_t restore_step_checkpoint(Engine &engine, llama_context *context, const std::string &owner, const std::vector<llama_token> &tokens);
/** Token count at which the state of this step is taken (before its answer), or 0 with a logged reason when none is kept. */
size_t step_checkpoint_boundary(Engine &engine, const StepRequest &step, const std::vector<llama_token> &tokens, size_t reused);
/** Token count where this prompt stops sharing tokens with the next turn of the same chat (the latest request without its tail), or 0
 *  with a logged reason when no turn checkpoint is kept. */
size_t turn_checkpoint_boundary(Engine &engine, const StepRequest &step, const std::vector<llama_token> &tokens, size_t reused);
/** Keeps the turn state of the first [count] tokens; same rules as [save_step_checkpoint], and the pair never exceeds the budget. */
void save_turn_checkpoint(Engine &engine, llama_context *context, const std::string &owner, const std::vector<llama_token> &tokens,
                          size_t count, size_t reused);
/** Keeps the state of the first [count] tokens (all of them are in the context now) when it fits the cap; logs one line.
 *  [reused] is the number of tokens restored at the start of the step; the line reports prefill = tokens.size() - reused. */
void save_step_checkpoint(Engine &engine, llama_context *context, const std::string &owner, const std::vector<llama_token> &tokens,
                          size_t count, size_t reused);
