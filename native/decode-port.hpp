#pragma once
// What a speculative decoder needs from the engine that owns its sequence: decode a batch of that sequence, draw from a
// row of the last decode, and run cache operations while no decode is in flight. The single-sequence path implements
// it on the context directly; a parallel lane implements it through the step group (lane-port.hpp), so a lane that is
// the only one decoding can verify drafts in a step it shares with whatever else the group is doing.
#include <llama.h>
#include <functional>

class DecodePort {
public:
    virtual ~DecodePort() = default;
    /** Decodes `batch` (tokens of the port's sequence at consecutive positions; rows flagged for output stay readable). 0 on success. */
    virtual int decode(const llama_batch &batch) = 0;
    /** Draws a token from row `row` of the last decode, with the state change of llama_sampler_sample. */
    virtual llama_token sample(llama_sampler *sampler, int32_t row) = 0;
    /** Runs `action` (sequence cuts, recurrent state snapshots) with no decode in flight. */
    virtual void between_steps(const std::function<void()> &action) = 0;
};
