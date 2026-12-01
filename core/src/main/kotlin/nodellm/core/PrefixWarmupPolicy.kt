package nodellm.core

/** When the master's stable prompt prefix may be decoded in the background, and when that work must stop. */
object PrefixWarmupPolicy {
    /** A streamed model re-reads its weights while prefilling; a warm-up estimated longer than this is skipped. */
    const val STREAMED_LIMIT_SECONDS = 60.0

    /**
     * Longest a warm-up may hold the inference lock. The snapshot exists only once the whole prefix is decoded, so a shorter
     * limit throws away all the work: on device a first prefill of 1343 tokens (page-fault bound) took 61.8 s and was stopped
     * before its snapshot was saved. A queued request that waits this long would have prefilled the same prefix itself.
     */
    const val RUN_LIMIT_MILLIS = 180_000L

    /**
     * Why a running warm-up stops, or null while it may continue. A queued client or master request stops it at its next
     * batch ([requested]): the request computes the same prefix and saves the snapshot itself at the boundary, so it never
     * waits behind a background prefill. A warm-up that already passed the boundary has saved its snapshot.
     */
    fun stopReason(elapsedMillis: Long, modelChanged: Boolean, switching: Boolean, requested: Boolean = false): String? = when {
        modelChanged -> "model-changed"
        switching -> "model-switch"
        requested -> "request-queued"
        elapsedMillis > RUN_LIMIT_MILLIS -> "time-limit"
        else -> null
    }

    /** Resident models always warm up; a streamed one only when the last measured prefill predicts it fits the limit. */
    fun allowed(streamed: Boolean, promptTokens: Int, prefillMillis: Int): Boolean {
        if (promptTokens <= 0) return false
        if (!streamed) return true
        return prefillMillis in 1..(STREAMED_LIMIT_SECONDS * 1000).toInt()
    }
}
