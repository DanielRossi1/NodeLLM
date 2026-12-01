#pragma once
// Per-step checkpoint of an exact-state request (recurrent or hybrid memory). After the prompt of a step is prefilled and
// before its answer is decoded, the sequence state is kept with the prompt tokens. The next step's prompt starts with those
// tokens (the answer's reasoning is stripped from history, see prompt-history.hpp), so only the new suffix is prefilled.
// Pure: the state bytes come from step-checkpoint-engine.cpp. Only one checkpoint is kept (the latest step).
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

/** A state larger than this is not kept; the next step prefills its prompt again (the reason is logged). */
constexpr size_t kStepCheckpointMaxBytes = size_t{256} << 20;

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
