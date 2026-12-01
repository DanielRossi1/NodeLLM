package nodellm.core

/**
 * Measured on the device for one model turn (diagnostic, never a quality signal). [prefillMs] covers the prompt tokens that were
 * decoded; [reusedTokens] were already in the owner's KV cache and cost nothing; [decodeMs] covers sampling the answer.
 */
data class GenerationTimings(val prefillMs: Int, val decodeMs: Int, val reasoningTokens: Int, val reusedTokens: Int, val majorFaults: Int = 0,
                             /** 0 decoded, 1 restored from RAM, 2 restored from disk (see native/prefix-snapshot-engine.hpp). */ val prefixSource: Int = 0,
                             /** Part of [majorFaults] after the prefix plan, up to the end of prompt decode. */ val prefillMajorFaults: Int = 0,
                             /** Part of [majorFaults] while the answer was sampled. */ val decodeMajorFaults: Int = 0,
                             /** Tokens of the stable prefix the native side planned for this turn (0 when none); a warm-up reports it. */
                             val prefixBoundary: Int = 0) {
    init { require(prefillMs >= 0 && decodeMs >= 0 && reasoningTokens >= 0 && reusedTokens >= 0 && majorFaults >= 0 && prefixSource in 0..2
        && prefillMajorFaults >= 0 && decodeMajorFaults >= 0 && prefixBoundary >= 0) }
    /** [majorFaults]: storage page-fault waits during the turn, prefix restore included (process-wide; expert mapping and streaming show here).
     *  The restore is [majorFaults] minus the two phases. */
    fun view(): Map<String, Int> = mapOf("prefillMs" to prefillMs, "decodeMs" to decodeMs,
        "reasoningTokens" to reasoningTokens, "reusedTokens" to reusedTokens, "majorFaults" to majorFaults,
        "prefixSource" to prefixSource, "prefillMajorFaults" to prefillMajorFaults, "decodeMajorFaults" to decodeMajorFaults)
}
