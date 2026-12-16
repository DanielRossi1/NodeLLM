package nodellm.core

/**
 * A measured prefill speed: [millis] spent decoding [tokens] prompt tokens. Only tokens that were really decoded count; the
 * tokens restored from the KV cache cost no time and would make the rate look far too fast.
 */
data class PrefixRate(val tokens: Int, val millis: Int) {
    init { require(tokens >= 0 && millis >= 0) { "A prefill rate has no negative tokens or time" } }

    /** True only for a measure built from enough decoded tokens to be trusted. */
    val trusted: Boolean get() = tokens >= MIN_DECODED_TOKENS && millis > 0

    /** Predicted milliseconds to prefill [promptTokens] at this rate; null when the rate is not trusted. */
    fun estimateMillis(promptTokens: Int): Long? =
        if (!trusted || promptTokens <= 0) null else promptTokens.toLong() * millis / tokens

    companion object {
        /** Fewer decoded tokens than this (a warm turn decoding the last few tokens) are too short to time reliably. */
        const val MIN_DECODED_TOKENS = 256

        val NONE = PrefixRate(0, 0)

        /**
         * The rate a finished turn contributes: its decoded prompt tokens (prompt minus reused) and their prefill time. A turn
         * that decoded too few tokens keeps [previous] instead, so a warm turn cannot skew the measure; with no trusted
         * previous measure the result is [NONE].
         */
        fun measure(promptTokens: Int, reusedTokens: Int, prefillMillis: Int, previous: PrefixRate?): PrefixRate {
            val fresh = PrefixRate((promptTokens - reusedTokens).coerceAtLeast(0), prefillMillis.coerceAtLeast(0))
            return if (fresh.trusted) fresh else previous?.takeIf { it.trusted } ?: NONE
        }
    }
}
