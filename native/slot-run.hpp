#pragma once
// One request in a parallel lane (docs/continuous-batching.md): chunked prompt prefill and token-by-token decode through
// the step group, with the same stop rules as the single-sequence path (generation.cpp): end of generation, output
// limit, cancellation, the reasoning budget that closes <think>, and the repetition guards. No JNI here: the caller
// adapts its callback to SlotSink (slot-jni.cpp), and the host tests drive it with a plain sink.
#include "batch-engine.hpp"
#include "sampling.hpp"
#include <functional>
#include <string>
#include <vector>

class SlotSink {
public:
    virtual ~SlotSink() = default;
    virtual bool cancelled() = 0;
    /** Bytes of the next piece; false stops the request (the receiver failed). */
    virtual bool emit(const char *data, size_t size) = 0;
};

struct SlotRequest {
    std::vector<llama_token> tokens; // the rendered prompt, as counted
    std::string prompt;              // its text: an open <think> at its end starts inside reasoning
    int maximum_tokens = 1;
    int reasoning_budget = 0;        // 0: no budget and no repetition guard, as in the single path
    std::string owner;               // master lane only: kept for this owner's next request after a normal finish
    bool master = false;
    size_t prefix_boundary = 0;      // tokens of the stable system prefix (0: none); pinned for other lanes, see batch-prefix.hpp
};

/** Same codes as GenerationStats: reason 0 stop, 1 output limit, 2 cancelled, 3 repetition. reused_tokens counts the kept
 *  master sequence and the pinned prefix adopted from the shared lane. */
struct SlotResult {
    int prompt_tokens = 0, completion_tokens = 0, reason = 2, reused_tokens = 0;
    int prefill_ms = 0, decode_ms = 0, reasoning_tokens = 0, seq = -1;
};

/** `sampler_for(prefilled_reasoning)` builds the request's sampler chain once the prompt's reasoning state is known. */
SlotResult run_slot(BatchEngine &batch, const llama_vocab *vocab, const SlotRequest &request,
                    const std::function<Sampler(bool)> &sampler_for, SlotSink &sink);
