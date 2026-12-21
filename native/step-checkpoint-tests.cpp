// Host checks for the per-step checkpoint rule (no llama): reuse only for an exact prefix with a token left to decode.
#include "prefix-snapshot.hpp"
#include "step-checkpoint.hpp"
#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>

namespace {
void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}

StepCheckpoint make(const std::string &key, std::vector<int32_t> tokens, size_t bytes) {
    return StepCheckpoint{key, std::move(tokens), std::vector<uint8_t>(bytes, 1)};
}
} // namespace

int main() {
    const std::vector<int32_t> prompt = {1, 2, 3, 4, 5};
    const std::string key = "owner|1|2048|256|256";

    expect(checkpoint_reuse(StepCheckpoint{}, key, prompt) == 0, "empty checkpoint reuses nothing");
    expect(checkpoint_reuse(make(key, {1, 2, 3}, 8), key, prompt) == 3, "exact prefix is reused whole");
    expect(checkpoint_reuse(make(key, {1, 2, 3, 4}, 8), key, {1, 2, 3, 4, 5, 6}) == 4, "longer prompt reuses the checkpoint");
    expect(checkpoint_reuse(make(key, prompt, 8), key, prompt) == 0, "equal prompt leaves no token to decode");
    expect(checkpoint_reuse(make(key, {1, 2, 3, 4, 5, 6}, 8), key, prompt) == 0, "longer checkpoint is not a prefix");
    expect(checkpoint_reuse(make(key, {1, 9}, 8), key, prompt) == 0, "diverging tokens reuse nothing");
    expect(checkpoint_reuse(make(key + "x", {1, 2}, 8), key, prompt) == 0, "other owner or configuration reuses nothing");
    expect(checkpoint_reuse(make(key, {}, 8), key, prompt) == 0, "zero-token checkpoint reuses nothing");

    expect(step_checkpoint_line(3, 2, 4096) == "Step checkpoint reuse=3 prefill=2 bytes=4096", "step line format");
    expect(step_checkpoint_skipped_line("state 2 bytes is over the cap 1") == "Step checkpoint skipped: state 2 bytes is over the cap 1",
           "skip line format");
    expect(kStepCheckpointMaxBytes == (size_t{256} << 20), "default cap is 256 MiB");

    expect(stable_turn_boundary({1, 2, 3, 4, 9}, {1, 2, 3, 4, 7, 8}) == 4, "boundary is the shared tokens");
    expect(stable_turn_boundary({1, 2}, {1, 2, 3}) == 2, "boundary of a prompt that is a prefix of the probe");
    expect(stable_turn_boundary({5, 6}, {7, 8}) == 0, "boundary with no shared tokens");

    // Probes are tried in order: the tool-result continuation first. A prompt shared whole by a probe is a usable boundary,
    // because the next step reuses all of it (checkpoint_reuse still needs a token of its own, which the next step has).
    const std::vector<int32_t> whole = {1, 2, 3, 4, 5, 6, 7, 8};
    const std::vector<int32_t> tool_shape = {1, 2, 3, 4, 5, 9, 9};
    expect(choose_turn_boundary(whole, {tool_shape, whole}, 0, 1) == 5, "the tool-result probe is tried first");
    expect(choose_turn_boundary(whole, {whole}, 0, 1) == 8, "a probe shared whole is a usable boundary");
    expect(choose_turn_boundary(whole, {tool_shape}, 5, 1) == 0, "a boundary not past the restored tokens is not used");
    expect(choose_turn_boundary(whole, {tool_shape}, 0, 6) == 0, "a boundary below the minimum is not used");
    expect(choose_turn_boundary(whole, {{1, 9}}, 0, 2) == 0, "a probe that diverges early gives no boundary");

    // Where prefill keeps a checkpoint: after the restored tokens, not past the prompt, not across a prefix capture still ahead.
    expect(checkpoint_stop(10, 0, 10, 0, false) == 10, "a checkpoint at the end of the prompt is kept");
    expect(checkpoint_stop(6, 0, 10, 0, false) == 6, "a checkpoint inside the prompt is kept");
    expect(checkpoint_stop(11, 0, 10, 0, false) == 0, "a checkpoint past the prompt is not kept");
    expect(checkpoint_stop(5, 5, 10, 0, false) == 0, "a checkpoint not past the restored tokens is not kept");
    expect(checkpoint_stop(10, 0, 10, 12, true) == 0, "a checkpoint is not kept across a prefix capture still ahead");
    expect(checkpoint_stop(12, 0, 20, 12, true) == 12, "a checkpoint after the prefix capture is kept");

    // Turn checkpoint: the next chat turn shares only the tokens before the tail of the latest request, so the step state (taken after
    // the tail) cannot match it and the turn state must.
    const std::vector<int32_t> next_turn = {1, 2, 3, 4, 20, 21, 22, 23, 24};      // the same history, then the answer and a new request
    const std::vector<int32_t> step_state = {1, 2, 3, 4, 5, 6, 7, 8};             // the previous prompt: history, request, tail
    const std::vector<int32_t> turn_state = {1, 2, 3, 4};                          // the previous prompt up to the tail
    const auto step_ckpt = make(key, step_state, 64), turn_ckpt = make(key, turn_state, 32);
    expect(checkpoint_reuse(step_ckpt, key, next_turn) == 0, "the step checkpoint does not match the next chat turn");
    const auto chosen = choose_checkpoint(step_ckpt, turn_ckpt, key, next_turn);
    expect(chosen.slot == CheckpointSlot::Turn && chosen.reuse == 4, "the turn checkpoint serves the next chat turn");
    const std::vector<int32_t> next_step = {1, 2, 3, 4, 5, 6, 7, 8, 30, 31};      // a tool step of the same run
    const auto later = choose_checkpoint(step_ckpt, turn_ckpt, key, next_step);
    expect(later.slot == CheckpointSlot::Step && later.reuse == 8, "the longer step checkpoint wins for a tool step");
    expect(choose_checkpoint(step_ckpt, turn_ckpt, key + "x", next_turn).slot == CheckpointSlot::None, "another owner restores neither");
    expect(choose_checkpoint(StepCheckpoint{}, StepCheckpoint{}, key, next_turn).reuse == 0, "no checkpoint, no choice");
    expect(choose_checkpoint(make(key, turn_state, 8), make(key, turn_state, 8), key, next_turn).slot == CheckpointSlot::Step, "a tie goes to the step slot");

    const auto both = plan_checkpoint_stops(40, 100, 20, 120, 0, false);
    expect(both.turn == 40 && both.step == 100, "both checkpoints are kept, turn first");
    expect(plan_checkpoint_stops(100, 100, 20, 120, 0, false).turn == 0, "a turn boundary equal to the step boundary is dropped");
    expect(plan_checkpoint_stops(40, 0, 20, 120, 0, false).turn == 40, "a turn checkpoint is kept alone");
    expect(plan_checkpoint_stops(40, 100, 20, 120, 64, true).turn == 0, "a turn boundary before a prefix capture is not kept");
    expect(plan_checkpoint_stops(10, 100, 20, 120, 0, false).turn == 0, "a turn boundary inside the restored tokens is not kept");
    expect(checkpoints_fit(kStepCheckpointMaxBytes / 2, kStepCheckpointMaxBytes / 2), "two halves fit");
    expect(!checkpoints_fit(kStepCheckpointMaxBytes - 1, 2), "the pair never exceeds the budget");
    expect(!checkpoints_fit(0, kTurnCheckpointMaxBytes + 1), "a turn state over half the budget is not kept");
    expect(turn_checkpoint_line("kept", 3, 2, 4096) == "Turn checkpoint kept reuse=3 prefill=2 bytes=4096", "turn line format");
    expect(turn_checkpoint_skipped_line("x") == "Turn checkpoint skipped: x", "turn skip line format");

    StepCheckpoint held = make(key, {1, 2}, 4);
    held.clear();
    expect(held.empty() && held.tokens.empty() && held.key.empty(), "clear frees the checkpoint");
    std::puts("step-checkpoint: 42 checks passed");
    return 0;
}
