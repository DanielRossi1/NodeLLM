package nodellm.core

/**
 * Engine ceilings shared by validation, presets and the native bridge. Contexts above [LEGACY_CONTEXT]
 * are allowed only when [ModelMemory.allowsContext] finds room for weights, KV cache and a margin.
 * Client keys keep their own per-request output limit (see [ClientSettings]).
 */
object RuntimeLimits {
    const val MAX_CONTEXT = 32768
    const val LEGACY_CONTEXT = 8192
    const val MAX_OUTPUT = MAX_CONTEXT - 1
    /** Allowance for compute buffers and runtime overhead on top of weights and KV (measured ~330 MiB at 16K). */
    const val RUNTIME_MARGIN_BYTES = 512L shl 20
    /** Largest context chosen by the automatic preset; a manual context may still go up to [MAX_CONTEXT]. */
    const val AUTOMATIC_CONTEXT_CAP = 16384
    /** llama.cpp default micro-batch: sliding-window layers keep window + ubatch cells, padded to 256. */
    const val MICRO_BATCH = 512
}
