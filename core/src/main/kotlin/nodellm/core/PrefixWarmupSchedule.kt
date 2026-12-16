package nodellm.core

/**
 * The progressive warm-up: the stable prefix is prefilled in chunks that end at multiples of [CHUNK_TOKENS]. The engine saves
 * the prefix at the end of each chunk (native prefix-progress.hpp), so an interrupted warm-up resumes from the last saved
 * chunk on the next attempt instead of starting over. Pure: the engine call is injected.
 */
object PrefixWarmupSchedule {
    /** Must equal kPrefixStepTokens in native/prefix-progress.hpp: the engine restores the saved chunk at this granularity. */
    const val CHUNK_TOKENS = 1024

    /** Stop reason when the engine saved nothing for a chunk (boundary 0): the chunks saved so far are kept. */
    const val NOT_SAVED = "prefix-not-saved"

    /**
     * One chunk attempt. [boundary] is the prefix length the engine saved (the target when finished, 0 when it could not save the
     * chunk). [reusedTokens] were restored from a saved chunk and [prefillMillis] is the engine's prefill time of the decoded rest;
     * both are read only when the chunk finished.
     */
    class Chunk(val boundary: Int, val stopped: String?, val reusedTokens: Int = 0, val prefillMillis: Int = 0)

    /**
     * The whole warm-up: [boundary] tokens are saved; [stopped] is the reason it was interrupted, or null when the prefix is complete.
     * [rate] is the prefill rate after the last finished chunk (the input rate when none measured): the caller stores it.
     */
    class Result(val boundary: Int, val stopped: String?, val rate: PrefixRate)

    /**
     * Runs chunks until the planned boundary is reached or a chunk is interrupted. [attempt] receives the chunk's target length
     * and its lock limit. Each finished chunk measures the device ([PrefixRate.measure]: decoded tokens and their time), so the next
     * chunk's limit follows it; an interrupted chunk measures nothing. An interrupted chunk is not retried here: the next warm-up or
     * request resumes from [Result.boundary], which is the last chunk that was saved.
     */
    fun run(promptTokens: Int, rate: PrefixRate, attempt: (target: Int, limitMillis: Long) -> Chunk): Result {
        var measured = rate
        var target = CHUNK_TOKENS
        var saved = 0
        while (target <= promptTokens + CHUNK_TOKENS) {
            val chunk = attempt(target, PrefixWarmupPolicy.chunkLimitMillis(CHUNK_TOKENS, measured))
            if (chunk.stopped != null) return Result(saved, chunk.stopped, measured)
            if (chunk.boundary == 0) return Result(saved, NOT_SAVED, measured) // not a completion: the rest of the prefix was never saved
            // Any other boundary completes the prefix: it ends before this target, or a saved copy of the whole prefix lies beyond it.
            if (chunk.boundary != target) return Result(chunk.boundary, null, measured)
            measured = PrefixRate.measure(target, chunk.reusedTokens, chunk.prefillMillis, measured)
            saved = target
            target += CHUNK_TOKENS
        }
        return Result(saved, null, measured)
    }
}
