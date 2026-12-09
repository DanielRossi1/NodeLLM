#pragma once
// llama_decode with page-fault accounting for streamed and expert-mapped weights (NodeDiagnostics, "major faults per token").
#include "llama.h"

class StreamedWeights;

/** Throws DecodeAborted (abort-signal.hpp) when the request was cancelled mid-graph; otherwise same as llama_decode, except that a successful block-streaming decode without a full ordered marker sweep
 * returns StreamedWeights::kDecodeUnverified (fail closed). Without streamed weights nothing is measured (no /proc read per token). After a
 * successful decode the draft source bound to the context (context-drafter.hpp), if any, mirrors the batch. */
int decode_metered(llama_context *context, StreamedWeights *weights, llama_batch batch);
