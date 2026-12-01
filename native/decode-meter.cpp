#include "decode-meter.hpp"
#include "page-faults.hpp"
#include "stream-weights.hpp"

int decode_metered(llama_context *context, StreamedWeights *weights, llama_batch batch) {
    if (!weights) return llama_decode(context, batch);
    const PageFaults before = read_page_faults();
    const int status = llama_decode(context, batch);
    weights->account_decode(before, read_page_faults(), batch.n_tokens);
    return status;
}
