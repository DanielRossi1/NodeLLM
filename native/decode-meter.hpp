#pragma once
// llama_decode with page-fault accounting for streamed and expert-mapped weights (NodeDiagnostics, "major faults per token").
#include "llama.h"

class StreamedWeights;

/** Same result as llama_decode. Without streamed weights nothing is measured (no /proc read per token). */
int decode_metered(llama_context *context, StreamedWeights *weights, llama_batch batch);
