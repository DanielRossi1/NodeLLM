package nodellm.core

/** When the master's stable prompt prefix may be decoded in the background, and when that work must stop. */
object PrefixWarmupPolicy {
    /** A streamed model re-reads its weights while prefilling; a warm-up estimated longer than this is skipped. */
    const val STREAMED_LIMIT_SECONDS = 60.0

    /**
     * Lock hold of one warm-up chunk when no prefill rate is known yet (the signature has no trusted prefill rate). With a
     * measured rate the limit follows the rate instead, see [chunkLimitMillis].
     */
    const val FALLBACK_LIMIT_MILLIS = 180_000L

    /** Bounds of a rate-derived chunk limit: a chunk never gets less than the minimum, and never holds the lock past the maximum. */
    const val MINIMUM_LIMIT_MILLIS = 30_000L
    const val MAXIMUM_LIMIT_MILLIS = 600_000L

    /**
     * Longest a warm-up chunk of [chunkTokens] may hold the inference lock, from the measured [rate] of this device (decoded
     * tokens and their time). A chunk that takes longer is stopped at a batch edge; the chunks it finished are saved, so the
     * next attempt resumes from the last one. Without a trusted rate the fallback applies.
     */
    fun chunkLimitMillis(chunkTokens: Int, rate: PrefixRate): Long {
        val estimate = rate.estimateMillis(chunkTokens) ?: return FALLBACK_LIMIT_MILLIS
        return (estimate * LIMIT_MARGIN_NUMERATOR / LIMIT_MARGIN_DENOMINATOR).coerceIn(MINIMUM_LIMIT_MILLIS, MAXIMUM_LIMIT_MILLIS)
    }

    /**
     * True while interactive work needs the CPU: a generation waits for the backend ([backendWaiting]) or the global queue holds
     * or runs any job ([queueIdle] false), which includes speech recognition and synthesis that never touch the language
     * model's lock. The warm-up is background work outside that queue, so it yields to all of them and starts again only
     * when the queue is idle; the master's jobs rank first in that queue, so they are included by the same rule. An open
     * microphone ([microphoneOpen], with its settle delay) counts too: capture and voice detection run before any job is queued.
     */
    fun interactiveBusy(backendWaiting: Boolean, queueIdle: Boolean, microphoneOpen: Boolean = false): Boolean =
        backendWaiting || !queueIdle || microphoneOpen

    /** Longest a warm-up waits for the device to become idle (microphone released, queue empty) before it gives up. */
    const val IDLE_WAIT_LIMIT_MILLIS = 10L * 60_000L
    /** [awaitIdle] gave up because the device stayed busy for the whole limit. */
    const val IDLE_WAIT_TIMEOUT = "idle-timeout"

    /**
     * Waits (polling every [pollMillis]) until [busy] is false. Returns null once idle, "model-changed" when [valid] turns false
     * (the model changed or is switching), or [IDLE_WAIT_TIMEOUT] after [limitMillis]; the clock and the sleep are the caller's.
     */
    fun awaitIdle(busy: () -> Boolean, valid: () -> Boolean, nowMillis: () -> Long, sleep: (Long) -> Unit,
                  pollMillis: Long, limitMillis: Long = IDLE_WAIT_LIMIT_MILLIS): String? {
        val deadline = nowMillis() + limitMillis
        while (busy()) {
            if (!valid()) return "model-changed"
            if (nowMillis() >= deadline) return IDLE_WAIT_TIMEOUT
            sleep(pollMillis)
        }
        return if (valid()) null else "model-changed"
    }

    /** Stop reason of a warm-up that yields to an open microphone; it resumes once the microphone is released and the queue is idle. */
    const val MICROPHONE_OPEN = "microphone-open"

    /**
     * Why a running warm-up chunk stops, or null while it may continue. A queued client or master request stops it at its next
     * batch ([requested]): the request reuses the chunks already saved and never waits behind a background prefill.
     */
    fun stopReason(elapsedMillis: Long, modelChanged: Boolean, switching: Boolean, requested: Boolean = false,
                   limitMillis: Long = FALLBACK_LIMIT_MILLIS, memoryLow: Boolean = false, microphoneOpen: Boolean = false): String? = when {
        modelChanged -> "model-changed"
        switching -> "model-switch"
        memoryLow -> LOW_MEMORY
        microphoneOpen -> MICROPHONE_OPEN
        requested -> "request-queued"
        elapsedMillis > limitMillis -> "time-limit"
        else -> null
    }

    /**
     * The log line of a warm-up that was cancelled or stopped by [stopReason]. A stop is a normal outcome, never an error: the
     * chunks saved so far are kept, and the next request or warm-up continues from the last of them.
     */
    fun stoppedLine(reason: String?, savedTokens: Int): String = when (reason) {
        "time-limit" -> "stopped at its time limit with $savedTokens prefix tokens saved: not an error, the next request continues"
        null -> "cancelled with $savedTokens prefix tokens saved: not an error"
        else -> "stopped ($reason) with $savedTokens prefix tokens saved: not an error, the next request continues"
    }

    /** Stop reason of a warm-up that ends because free RAM is low: judged before a cold chunk starts, or reported by the engine. */
    const val LOW_MEMORY = "low-memory"

    /**
     * Free RAM a cold warm-up chunk must have before it starts: the native reserve of a KV growth (kKvGrowthReserveBytes, 256 MiB,
     * native/kv-growth-guard.hpp) plus an allowance for one chunk's cache and snapshot. The allowance is a policy value, not measured.
     */
    const val MEMORY_RESERVE_BYTES = 512L shl 20

    /** True when [availableBytes] of free RAM leave no room for a chunk: the chunk is not started (see [LOW_MEMORY]). */
    fun lowMemory(availableBytes: Long): Boolean = availableBytes < MEMORY_RESERVE_BYTES

    /** Resident models always warm up; a streamed one only when the last measured prefill predicts it fits the limit. */
    fun allowed(streamed: Boolean, promptTokens: Int, rate: PrefixRate): Boolean {
        if (promptTokens <= 0) return false
        if (!streamed) return true
        val estimate = rate.estimateMillis(promptTokens) ?: return false
        return estimate in 1..(STREAMED_LIMIT_SECONDS * 1000).toLong()
    }

    /** A chunk limit is 1.25 times the estimate: a short margin for the batch edge and the snapshot write. */
    private const val LIMIT_MARGIN_NUMERATOR = 5L
    private const val LIMIT_MARGIN_DENOMINATOR = 4L
}
