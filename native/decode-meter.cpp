#include "decode-meter.hpp"
#include "context-drafter.hpp"
#include "page-faults.hpp"
#include "stream-weights.hpp"

int decode_metered(llama_context *context, StreamedWeights *weights, llama_batch batch) {
    const PageFaults before = weights ? read_page_faults() : PageFaults{};
    const int status = llama_decode(context, batch);
    if (weights) weights->account_decode(before, read_page_faults(), batch.n_tokens);
    // A bound draft source (MTP head) mirrors every decode so its own history stays aligned with the target's.
    if (status == 0)
        if (ContextDrafter *drafter = drafter_for(context)) drafter->decoded(batch);
    return status;
}
