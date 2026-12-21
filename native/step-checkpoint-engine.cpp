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
    if (owner.empty() || !exact_state(engine) || (engine.step.empty() && engine.turn.empty())) return 0;
    const std::vector<int32_t> prompt(tokens.begin(), tokens.end());
    const auto choice = choose_checkpoint(engine.step, engine.turn, prefix_key(engine, owner), prompt);
    if (choice.slot == CheckpointSlot::None) return 0;
    auto &slot = choice.slot == CheckpointSlot::Step ? engine.step : engine.turn;
    if (restore_sequence(context, slot.state)) {
        if (choice.slot == CheckpointSlot::Turn) record_native_log(turn_checkpoint_line("restored", choice.reuse, tokens.size() - choice.reuse, slot.state.size()));
        return choice.reuse;
    }
    // A refused state leaves the context empty; the request then prefills from the system prefix or from nothing.
    record_native_log("Step checkpoint restore refused: state dropped");
    slot.clear();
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

size_t turn_checkpoint_boundary(Engine &engine, const StepRequest &step, const std::vector<llama_token> &tokens, size_t reused) {
    if (step.owner.empty() || step.prefill_only || !exact_state(engine)) return 0;
    const auto index = static_cast<size_t>(step.settled_index);
    if (step.settled_index < 0 || index >= step.roles.size() || step.roles[index] != "user" || step.settled_turn.empty()) { engine.turn.clear(); return 0; }
    // The next turn of the chat: the same messages up to the latest request, which is now history (no tail), then the answer.
    std::vector<std::string> roles(step.roles.begin(), step.roles.begin() + static_cast<std::ptrdiff_t>(index) + 1);
    std::vector<std::string> contents(step.contents.begin(), step.contents.begin() + static_cast<std::ptrdiff_t>(index) + 1);
    contents.back() = step.settled_turn;
    roles.push_back("assistant"); contents.push_back("x");
    try {
        const auto next = measure_prompt(engine, roles, contents, step.tools, step.thinking).tokens;
        const std::vector<int32_t> prompt(tokens.begin(), tokens.end());
        const size_t at = stable_turn_boundary(prompt, std::vector<int32_t>(next.begin(), next.end()));
        if (at > reused && at >= kMinimumPrefixTokens && at <= tokens.size()) return at;
        if (at <= reused) return 0; // a later step of the same run: the state kept by its first step still serves the next turn
        engine.turn.clear();
        record_native_log(turn_checkpoint_skipped_line("shared head " + std::to_string(at) + " of " + std::to_string(tokens.size()) + " prompt tokens after " + std::to_string(reused) + " restored"));
    } catch (const std::exception &error) {
        engine.turn.clear();
        record_native_log(turn_checkpoint_skipped_line(std::string("probe failed: ") + error.what()));
    }
    return 0;
}

void save_turn_checkpoint(Engine &engine, llama_context *context, const std::string &owner, const std::vector<llama_token> &tokens,
                          size_t count, size_t reused) {
    auto drop = [&](const std::string &reason) { engine.turn.clear(); record_native_log(turn_checkpoint_skipped_line(reason)); };
    if (owner.empty()) return;
    if (!snapshot_allowed(engine, count)) return drop("sliding window evicts tokens of the prompt");
    const size_t size = llama_state_seq_get_size_ext(context, 0, LLAMA_STATE_SEQ_FLAGS_NONE);
    if (size > kTurnCheckpointMaxBytes) return drop("state " + std::to_string(size) + " bytes is over the cap " + std::to_string(kTurnCheckpointMaxBytes));
    auto state = capture_sequence(context);
    if (state.empty()) return drop("the context exported no state");
    engine.turn.key = prefix_key(engine, owner);
    engine.turn.tokens.assign(tokens.begin(), tokens.begin() + static_cast<std::ptrdiff_t>(count));
    engine.turn.state = std::move(state);
    record_native_log(turn_checkpoint_line("kept", reused, tokens.size() - reused, engine.turn.state.size()));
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
    if (!engine.turn.empty() && !checkpoints_fit(engine.step.state.size(), engine.turn.state.size())) { // the later state of this prompt wins
        engine.turn.clear();
        record_native_log(turn_checkpoint_skipped_line("dropped: with the step checkpoint it is over the budget"));
    }
    record_native_log(step_checkpoint_line(reused, tokens.size() - reused, engine.step.state.size()));
}
