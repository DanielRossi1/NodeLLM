#include "step-checkpoint-engine.hpp"
#include "engine.hpp"
#include "step-checkpoint.hpp"
#include "prefix-boundary.hpp"
#include "prefix-reuse-mode.hpp"
#include "prefix-snapshot-engine.hpp"
#include "prefix-snapshot-llama.hpp"
#include "prompt-tokens.hpp"
#include "llama-log.hpp"
#include <exception>

namespace {
bool exact_state(const Engine &engine) { return prefix_reuse_mode(engine) == PrefixReuseMode::ExactState; }

void skip(Engine &engine, const std::string &reason) {
    engine.step.clear(); // the latest prompt keeps no state, so an older one must not outlive it
    record_native_log(step_checkpoint_skipped_line(reason));
}

// The prompt followed by one message of the next step: an answer and its tool result (first), or only an answer (fallback for
// templates without a tool role).
std::vector<int32_t> probe_tokens(Engine &engine, const StepRequest &step, std::vector<std::string> roles, std::vector<std::string> contents) {
    roles.insert(roles.begin(), step.roles.begin(), step.roles.end());
    contents.insert(contents.begin(), step.contents.begin(), step.contents.end());
    return measure_prompt(engine, roles, contents, step.tools, step.thinking).tokens;
}
} // namespace

size_t restore_step_checkpoint(Engine &engine, llama_context *context, const std::string &owner, const std::vector<llama_token> &tokens) {
    if (owner.empty() || !exact_state(engine) || engine.step.empty()) return 0;
    const size_t reuse = checkpoint_reuse(engine.step, prefix_key(engine, owner), tokens);
    if (reuse == 0) return 0;
    if (restore_sequence(context, engine.step.state)) return reuse;
    // A refused state leaves the context empty; the request then prefills from the system prefix or from nothing.
    record_native_log("Step checkpoint restore refused: state dropped");
    engine.step.clear();
    return 0;
}

size_t step_checkpoint_boundary(Engine &engine, const StepRequest &step, const std::vector<llama_token> &tokens, size_t reused) {
    if (step.owner.empty() || step.prefill_only) return 0;
    if (!exact_state(engine)) { skip(engine, "partial-kv model, the partial KV reuse covers it"); return 0; }
    const std::vector<int32_t> prompt(tokens.begin(), tokens.end());
    std::vector<std::vector<int32_t>> probes; // a probe that the template rejects is reported and the others still count
    std::string failure;
    auto add = [&](std::vector<std::string> roles, std::vector<std::string> contents) {
        try {
            probes.push_back(probe_tokens(engine, step, std::move(roles), std::move(contents)));
        } catch (const std::exception &error) {
            failure += std::string("; probe failed: ") + error.what();
        }
    };
    add({"assistant", "tool"}, {"x", "x"});
    add({"assistant"}, {"x"});
    if (const size_t at = choose_turn_boundary(prompt, probes, reused, kMinimumPrefixTokens)) return at;
    std::string shares;
    for (const auto &probe : probes) shares += (shares.empty() ? "" : ", ") + std::to_string(stable_turn_boundary(prompt, probe));
    skip(engine, "no stable turn boundary of " + std::to_string(prompt.size()) + " prompt tokens after " + std::to_string(reused) +
        " restored; shared prefix per probe: " + (shares.empty() ? "none" : shares) + failure);
    return 0;
}

void save_step_checkpoint(Engine &engine, llama_context *context, const std::string &owner, const std::vector<llama_token> &tokens,
                          size_t count, size_t reused) {
    if (owner.empty()) return;
    if (!snapshot_allowed(engine, count)) return skip(engine, "sliding window evicts tokens of the prompt");
    const size_t size = llama_state_seq_get_size_ext(context, 0, LLAMA_STATE_SEQ_FLAGS_NONE);
    if (size > kStepCheckpointMaxBytes) return skip(engine, "state " + std::to_string(size) + " bytes is over the cap " + std::to_string(kStepCheckpointMaxBytes));
    auto state = capture_sequence(context);
    if (state.empty()) return skip(engine, "the context exported no state");
    engine.step.key = prefix_key(engine, owner);
    engine.step.tokens.assign(tokens.begin(), tokens.begin() + static_cast<std::ptrdiff_t>(count));
    engine.step.state = std::move(state);
    record_native_log(step_checkpoint_line(reused, tokens.size() - reused, engine.step.state.size()));
}
