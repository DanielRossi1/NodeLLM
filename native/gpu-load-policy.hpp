#pragma once
// What the GPU path does and does not serve (docs/inference-device.md). Pure decisions, shared by the load, the generation loop
// and the host tests. The GPU runs every layer on the OpenCL device with an F16 KV cache and resident weights.
#include "ggml.h"

/** Null when a GPU load is allowed; otherwise the reason the engine refuses it (the app then loads on the CPU). */
inline const char *gpu_load_refusal(bool streaming, int cache_type, bool device_found) {
    if (streaming || cache_type != GGML_TYPE_F16) return "GPU inference needs resident weights and the F16 KV cache";
    return device_found ? nullptr : "The GPU backend is not loaded";
}

/**
 * Prompt-lookup speculation verifies draft batches whose rows must equal single-token decode. Off on the GPU (unverified there) and for
 * expert-mapped weights. It also runs inside an open reasoning block (measured 9 December on Qwen3.5-2B: byte-identical text, +20 % decode,
 * see docs/decode-speed.md): the batch is capped to the reasoning tokens left (ReasoningBudget::left), so the budget closes exactly where
 * plain decoding closes it. Block streaming verifies a batch in one sweep of the ring (host check:
 * speculative-streamed-llama), so it may speculate: the batch amortises the storage read of that sweep.
 */
inline bool speculation_allowed(bool expert_mapped, bool gpu) { return !expert_mapped && !gpu; }

/** Per-token recurrent snapshots exist only to roll back rejected drafts; without speculation none are kept. */
inline unsigned recurrent_snapshots(bool gpu, unsigned max_draft) { return gpu ? 0 : max_draft; }
