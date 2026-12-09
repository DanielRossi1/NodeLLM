#include "decode-meter.hpp"
#include "abort-signal.hpp"
#include "context-drafter.hpp"
#include "page-faults.hpp"
#include "stream-weights.hpp"

int decode_metered(llama_context *context, StreamedWeights *weights, llama_batch batch) {
    const PageFaults before = weights ? read_page_faults() : PageFaults{};
    const uint64_t passes = weights ? weights->begin_decode() : 0;
    int status = llama_decode(context, batch);
    if (status == kDecodeAbortedStatus) throw DecodeAborted(); // the request's abort callback stopped the graph; memory is rolled back
    if (weights) {
        status = weights->verify_decode(passes, status); // a block-streaming decode must have run a full, ordered sweep
        weights->account_decode(before, read_page_faults(), batch.n_tokens);
    }
    // A bound draft source (MTP head) mirrors every decode so its own history stays aligned with the target's.
    if (status == 0)
        if (ContextDrafter *drafter = drafter_for(context)) drafter->decoded(batch);
    return status;
}
