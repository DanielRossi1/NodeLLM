package nodellm.core

/**
 * The prefill rate of the prefix signature counts only decoded tokens. Regression for the Bonsai device run: a warm turn
 * (2949 prompt tokens, 2869 reused, 9236 ms for the 80 decoded) stored "9236 ms for 2949 tokens" (about 320 tok/s, really
 * about 8.7 tok/s), so a 1024-token warm-up chunk got a 30 s limit, was cancelled twice and saved nothing.
 */
fun main() {
    // 1. A warm turn does not overwrite or skew the measured rate: it keeps the previous trusted one.
    val cold = PrefixRate(2949, 333_000)
    check(PrefixRate.measure(promptTokens = 2949, reusedTokens = 2869, prefillMillis = 9236, previous = cold) == cold) {
        "a warm turn with 80 decoded tokens keeps the previous rate"
    }
    check(PrefixRate.measure(promptTokens = 2949, reusedTokens = 2869, prefillMillis = 9236, previous = null) == PrefixRate.NONE) {
        "a warm turn without a previous rate stays unmeasured, not 320 tok/s"
    }
    check(PrefixRate.measure(promptTokens = 2949, reusedTokens = 2869, prefillMillis = 9236, previous = PrefixRate(80, 9236)) == PrefixRate.NONE) {
        "an untrusted previous rate is not carried over"
    }
    check(PrefixRate.measure(promptTokens = 2949, reusedTokens = 2949 - 255, prefillMillis = 9000, previous = cold) == cold) {
        "255 decoded tokens are below the minimum"
    }
    check(PrefixRate.measure(promptTokens = 2949, reusedTokens = 2949 - 256, prefillMillis = 9000, previous = cold) == PrefixRate(256, 9000)) {
        "256 decoded tokens are the smallest trusted measure"
    }

    // 2. A cold turn (nothing reused) does overwrite the rate with its decoded tokens and their time.
    check(PrefixRate.measure(promptTokens = 2949, reusedTokens = 0, prefillMillis = 333_000, previous = PrefixRate(1000, 10_000)) == cold) {
        "a cold turn replaces the previous rate"
    }
    check(PrefixRate.measure(promptTokens = 1400, reusedTokens = 200, prefillMillis = 9_000, previous = null) == PrefixRate(1200, 9_000)) {
        "the rate counts the prompt tokens that were decoded, not the prompt"
    }

    // 3. The limit for a 1024-token chunk at 8.9 tok/s is about 144 s (115 s of prefill with the 1.25 margin).
    val at89 = PrefixRate(890, 100_000)
    val limit = PrefixWarmupPolicy.chunkLimitMillis(PrefixWarmupSchedule.CHUNK_TOKENS, at89)
    check(limit in 143_000L..144_500L) { "1024 tokens at 8.9 tok/s: limit about 144 s, got $limit ms" }
    check(PrefixWarmupPolicy.chunkLimitMillis(PrefixWarmupSchedule.CHUNK_TOKENS, PrefixRate(80, 9236)) == PrefixWarmupPolicy.FALLBACK_LIMIT_MILLIS) {
        "the untrusted 80-token measure never sets a limit"
    }

    // 4. The streamed gate uses the same rate: an untrusted rate is not allowed, a trusted slow one is refused past 60 s.
    check(!PrefixWarmupPolicy.allowed(streamed = true, promptTokens = 2949, rate = PrefixRate(80, 9236))) { "untrusted streamed rate is skipped" }
    check(!PrefixWarmupPolicy.allowed(streamed = true, promptTokens = 2949, rate = at89)) { "8.9 tok/s streamed prompt of 2949 tokens is over 60 s" }

    // 5. The old format (full-prompt prefill time, version 2) is ignored, never misread as a rate.
    val old = FieldCodec.encode(listOf("prefix-signature-2", "owner", "low", "", "", FieldCodec.encode(emptyList()), "2949", "9236"))
    check(runCatching { PrefixSignature.decode(old) }.isFailure) { "a version 2 signature is not decoded" }
    val current = PrefixSignature.of(GenerationParameters(cacheOwner = "owner"), 2949, PrefixRate(2949, 333_000))
    check(PrefixSignature.decode(current.encode()) == current) { "a version 3 signature round-trips its rate" }
    println("Prefix rate checks passed: warm turn keeps the rate, cold turn measures, 1024 chunk limit 144 s, old format ignored")
}
