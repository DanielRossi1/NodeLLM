package nodellm.core

/**
 * Engine ceilings shared by validation, presets and the native bridge. Contexts above [LEGACY_CONTEXT]
 * are allowed only when [ModelMemory.allowsContext] finds room for weights, KV cache and a margin.
 * Client keys keep their own per-request output limit (see [ClientSettings]).
 */
object RuntimeLimits {
    /** Sanity ceiling only (1M tokens, above every published trained length); llama.cpp sizes the KV in 64-bit, so the model's own n_ctx_train and the RAM decide. */
    const val MAX_CONTEXT = 1_048_576
    const val LEGACY_CONTEXT = 8192
    const val MAX_OUTPUT = MAX_CONTEXT - 1
    /** Allowance for compute buffers and runtime overhead on top of weights and KV (measured ~330 MiB at 16K). */
    const val RUNTIME_MARGIN_BYTES = 512L shl 20
    /** Largest context the Automatic preset picks on its own; the master can choose up to the trained length with the slider at Load. */
    const val AUTOMATIC_CONTEXT_CAP = 32768
    /** llama.cpp default micro-batch: sliding-window layers keep window + ubatch cells, padded to 256. */
    const val MICRO_BATCH = 512
    /** Rollback snapshots per recurrent sequence: native NgramDraftConfig::max_draft (engine-memory.cpp n_rs_seq); 0 on the GPU. */
    const val RECURRENT_SNAPSHOTS = 3
}
