#pragma once
// Per-step checkpoint of an exact-state request (recurrent or hybrid memory). After the prompt of a step is prefilled and
// before its answer is decoded, the sequence state is kept with the prompt tokens. The next step's prompt starts with those
// tokens (the answer's reasoning is stripped from history, see prompt-history.hpp), so only the new suffix is prefilled.
// A second checkpoint, the turn checkpoint, serves the next turn of the same chat: that turn renders the latest user message
// without its per-turn tail (notes, effort guidance, clock), so the next prompt shares only the tokens before the tail and the
// step checkpoint (taken after the tail) cannot match it. The turn checkpoint is taken where the two renderings diverge.
// Pure: the state bytes come from step-checkpoint-engine.cpp. One checkpoint of each kind is kept (the latest).
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

/** A state larger than this is not kept; the next step prefills its prompt again (the reason is logged). */
constexpr size_t kStepCheckpointMaxBytes = size_t{256} << 20;

/** The turn checkpoint is only kept when it takes at most half of the budget, and both together never exceed [kStepCheckpointMaxBytes]. */
constexpr size_t kTurnCheckpointMaxBytes = kStepCheckpointMaxBytes / 2;

/** True when a turn checkpoint of [turn] bytes may stay next to a step checkpoint of [step] bytes. */
inline bool checkpoints_fit(size_t step, size_t turn) { return turn <= kTurnCheckpointMaxBytes && step + turn <= kStepCheckpointMaxBytes; }

struct StepCheckpoint {
    std::string key;             // owner and runtime configuration (prefix_key in prefix-snapshot-engine.cpp)
    std::vector<int32_t> tokens; // exact prompt the state was produced from
    std::vector<uint8_t> state;  // llama sequence state (llama_state_seq_get_data_ext)

    bool empty() const { return state.empty(); }
    void clear() { key.clear(); tokens.clear(); state.clear(); }
};

/**
 * Tokens of [checkpoint] that a prompt [tokens] of [key] can reuse: all of them when they are its exact prefix and at least
 * one token remains to decode. Equal length is 0 on purpose: the logits of the last token are only produced by a decode.
 */
inline size_t checkpoint_reuse(const StepCheckpoint &checkpoint, const std::string &key, const std::vector<int32_t> &tokens) {
    if (checkpoint.empty() || checkpoint.key != key) return 0;
    const size_t length = checkpoint.tokens.size();
    if (length == 0 || length >= tokens.size()) return 0;
    for (size_t i = 0; i < length; ++i) {
        if (checkpoint.tokens[i] != tokens[i]) return 0;
    }
    return length;
}

/**
 * Stable boundary of a prompt: the tokens it shares with [probe], a prompt that continues it with one message of a next
 * step. The next step repeats the prompt up to the turn it opens, so the state is taken there, before the generation prompt.
 * An assistant continuation can share the generation prompt as well (thinking off repeats the empty think block) and then
 * overstates the boundary; the tool-result continuation is the shape that follows an answer (see choose_turn_boundary).
 */
inline size_t stable_turn_boundary(const std::vector<int32_t> &tokens, const std::vector<int32_t> &probe) {
    const size_t limit = tokens.size() < probe.size() ? tokens.size() : probe.size();
    size_t count = 0;
    while (count < limit && tokens[count] == probe[count]) ++count;
    return count;
}

/**
 * First usable boundary of [probes] in order: past the [reused] tokens, at least [minimum] long, and not more than the prompt.
 * A boundary at the end of the prompt is kept: the next step reuses the whole prompt, and checkpoint_reuse still needs one token
 * of its own to decode. Returns 0 when no probe gives a usable boundary.
 */
inline size_t choose_turn_boundary(const std::vector<int32_t> &tokens, const std::vector<std::vector<int32_t>> &probes, size_t reused,
                                   size_t minimum) {
    for (const auto &probe : probes) {
        const size_t at = stable_turn_boundary(tokens, probe);
        if (at > reused && at >= minimum && at <= tokens.size()) return at;
    }
    return 0;
}

/**
 * Offset at which the prefill of a request keeps its checkpoint at [at], or 0 when it is not kept there. The offset must follow
 * the restored tokens, not pass the prompt, and not cut a stable prefix capture that is still ahead of it.
 */
inline size_t checkpoint_stop(size_t at, size_t reused, size_t end, size_t prefix_boundary, bool capture) {
    const bool usable = at > reused && at <= end && (!capture || prefix_boundary <= at);
    return usable ? at : 0;
}

/** Which saved state a prompt restores. */
enum class CheckpointSlot { None, Step, Turn };
struct CheckpointChoice { CheckpointSlot slot = CheckpointSlot::None; size_t reuse = 0; };

/** The checkpoint that reuses most of [tokens]; a tie goes to the step checkpoint (the later state of the same prompt). */
inline CheckpointChoice choose_checkpoint(const StepCheckpoint &step, const StepCheckpoint &turn, const std::string &key,
                                          const std::vector<int32_t> &tokens) {
    const size_t from_step = checkpoint_reuse(step, key, tokens), from_turn = checkpoint_reuse(turn, key, tokens);
    if (from_step == 0 && from_turn == 0) return {};
    return from_step >= from_turn ? CheckpointChoice{CheckpointSlot::Step, from_step} : CheckpointChoice{CheckpointSlot::Turn, from_turn};
}

/** Offsets where a prefill keeps its checkpoints, ascending; 0 when that checkpoint is not kept in this request. */
struct CheckpointStops { size_t turn = 0, step = 0; };

/**
 * [turn_at] and [step_at] are the boundaries asked for (0: none). Each must be usable as in [checkpoint_stop]; a turn boundary that
 * is not before the step boundary is dropped, since the step checkpoint already holds the same or a later state of that prompt.
 */
inline CheckpointStops plan_checkpoint_stops(size_t turn_at, size_t step_at, size_t reused, size_t end, size_t prefix_boundary, bool capture) {
    CheckpointStops stops;
    stops.step = checkpoint_stop(step_at, reused, end, prefix_boundary, capture);
    stops.turn = checkpoint_stop(turn_at, reused, end, prefix_boundary, capture);
    if (stops.step != 0 && stops.turn >= stops.step) stops.turn = 0;
    return stops;
}

/** Log line of a turn checkpoint [verb] ("kept" or "restored"): same fields as [step_checkpoint_line]. */
inline std::string turn_checkpoint_line(const char *verb, size_t reuse, size_t prefill, size_t bytes) {
    char text[140];
    std::snprintf(text, sizeof text, "Turn checkpoint %s reuse=%zu prefill=%zu bytes=%zu", verb, reuse, prefill, bytes);
    return text;
}

/** Log line of a step that kept (or restored) a checkpoint: reuse = tokens restored, prefill = tokens decoded. */
inline std::string step_checkpoint_line(size_t reuse, size_t prefill, size_t bytes) {
    char text[120];
    std::snprintf(text, sizeof text, "Step checkpoint reuse=%zu prefill=%zu bytes=%zu", reuse, prefill, bytes);
    return text;
}

/** Log line of a step that kept no checkpoint, with the reason. */
inline std::string step_checkpoint_skipped_line(const std::string &reason) {
    return "Step checkpoint skipped: " + reason;
}

/** Log line of a request that kept no turn checkpoint, with the reason. */
inline std::string turn_checkpoint_skipped_line(const std::string &reason) {
    return "Turn checkpoint skipped: " + reason;
}
