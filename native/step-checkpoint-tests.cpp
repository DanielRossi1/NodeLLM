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

    StepCheckpoint held = make(key, {1, 2}, 4);
    held.clear();
    expect(held.empty() && held.tokens.empty() && held.key.empty(), "clear frees the checkpoint");
    std::puts("step-checkpoint: 26 checks passed");
    return 0;
}
