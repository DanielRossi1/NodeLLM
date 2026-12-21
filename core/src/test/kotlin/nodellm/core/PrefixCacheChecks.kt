package nodellm.core

/** Prefix cache records and warm-up policy: lossless signature round trip, stable model tags, queue and streaming gates. */
fun main() {
    val fields = listOf("", "a:b", "line\nbreak", "ünïcode ✓", "")
    check(FieldCodec.decode(FieldCodec.encode(fields)) == fields)
    check(FieldCodec.decode(FieldCodec.encode(emptyList())).isEmpty())
    check(FieldCodec.decode(FieldCodec.encode(listOf(""))) == listOf(""))
    runCatching { FieldCodec.decode("2:YQ==") }.also { check(it.isFailure) { "count mismatch must be rejected" } }

    val tool = ModelTool("web.fetch", "Read a page: \"quoted\" text", "url", "Public HTTPS URL",
        listOf("offset" to "Character offset", "limit" to ""), setOf("offset"))
    val signature = PrefixSignature("owner-1", "low", "Be brief.\n\nUse ✓.", "", listOf(tool), 1331, PrefixRate(1024, 26000))
    check(PrefixSignature.decode(signature.encode()) == signature)
    check(PrefixSignature.decode(PrefixSignature("o", "auto", "", "", emptyList(), 1, PrefixRate.NONE).encode()).tools.isEmpty())
    // Argument types are part of the rendered tool schema: a replayed signature must keep them (regression: lost types changed the prefix).
    val typed = ModelTool("user.ask", "Ask.", "question", "Question", listOf("choices" to "Options", "count" to "Count", "ids" to "Ids"),
        setOf("choices"), mapOf("choices" to ArgumentType.Choice(listOf("A", "B|C")), "count" to ArgumentType.Integer(1, 9),
            "ids" to ArgumentType.TextList))
    val flagged = ModelTool("flag.set", "Set.", "flag", "Flag", emptyList(), emptySet(), mapOf("flag" to ArgumentType.Boolean))
    val typedSignature = PrefixSignature("owner-2", "auto", "", "", listOf(typed, flagged), 10, PrefixRate(1024, 5))
    check(PrefixSignature.decode(typedSignature.encode()) == typedSignature) { "argument types survive a signature round trip" }
    val older = FieldCodec.decode(signature.encode()).toMutableList().apply { this[0] = "prefix-signature-0" }
    runCatching { PrefixSignature.decode(FieldCodec.encode(older)) }
        .also { check(it.isFailure) { "unknown version must be rejected" } }

    val tag = PrefixCacheTag.of("MiniCPM5", "1234", "5678")
    check(tag == PrefixCacheTag.of("MiniCPM5", "1234", "5678") && tag.length == 16 && tag.all { it in "0123456789abcdef" })
    // Regression: name, size and modification time alone could not tell a replaced file from the old one.
    val shaA = "a".repeat(64); val shaB = "b".repeat(64)
    check(PrefixCacheTag.ofModelFile("m.gguf", 10, 20, shaA) != PrefixCacheTag.ofModelFile("m.gguf", 10, 20, shaB) &&
        PrefixCacheTag.ofModelFile("m.gguf", 10, 20, shaA) == PrefixCacheTag.ofModelFile("m.gguf", 10, 20, shaA) &&
        PrefixCacheTag.ofModelFile("m.gguf", 10, 20, null) == PrefixCacheTag.of("m.gguf", "10", "20") &&
        PrefixCacheTag.ofModelFile("m.gguf", 10, 20, null) != PrefixCacheTag.ofModelFile("m.gguf", 10, 20, shaA)) { "the registry hash is part of the tag" }
    check(tag != PrefixCacheTag.of("MiniCPM5", "1234", "5679") && PrefixCacheTag.of("a", "bc") != PrefixCacheTag.of("ab", "c"))

    // A queued request stops a warm-up at its next batch; a model change, a switch or the run limit stop it too.
    check(PrefixWarmupPolicy.stopReason(elapsedMillis = 0, modelChanged = false, switching = false) == null)
    check(PrefixWarmupPolicy.stopReason(elapsedMillis = 26_000, modelChanged = false, switching = false) == null)
    check(PrefixWarmupPolicy.stopReason(elapsedMillis = 1, modelChanged = true, switching = false) == "model-changed")
    check(PrefixWarmupPolicy.stopReason(elapsedMillis = 1, modelChanged = false, switching = true) == "model-switch")
    // Device evidence: a 1343-token first prefill took 61.8 s and was cut before its snapshot existed; no time limit under 180 s may do that.
    check(PrefixWarmupPolicy.stopReason(elapsedMillis = 61_769, modelChanged = false, switching = false) == null)
    check(PrefixWarmupPolicy.stopReason(elapsedMillis = 1, modelChanged = false, switching = false, requested = true) == "request-queued")
    check(PrefixWarmupPolicy.stopReason(elapsedMillis = 1, modelChanged = true, switching = false, requested = true) == "model-changed")
    check(PrefixWarmupPolicy.stopReason(elapsedMillis = 1, modelChanged = false, switching = false, requested = false) == null)
    check(PrefixWarmupPolicy.FALLBACK_LIMIT_MILLIS >= 180_000L)
    check(PrefixWarmupPolicy.stopReason(PrefixWarmupPolicy.FALLBACK_LIMIT_MILLIS, false, false) == null)
    check(PrefixWarmupPolicy.stopReason(PrefixWarmupPolicy.FALLBACK_LIMIT_MILLIS + 1, false, false) == "time-limit")
    // A streamed model is allowed when its estimate for the whole prompt (promptTokens at the measured rate) is within 60 s.
    val fast = PrefixRate(1331, 26_000)
    check(PrefixWarmupPolicy.allowed(streamed = false, promptTokens = 1331, rate = fast))
    check(!PrefixWarmupPolicy.allowed(streamed = false, promptTokens = 0, rate = fast))
    check(PrefixWarmupPolicy.allowed(streamed = true, promptTokens = 1331, rate = PrefixRate(1331, 60_000)))
    check(!PrefixWarmupPolicy.allowed(streamed = true, promptTokens = 1331, rate = PrefixRate(1331, 60_001)))
    check(!PrefixWarmupPolicy.allowed(streamed = true, promptTokens = 1331, rate = PrefixRate.NONE))
    check(PrefixWarmupPolicy.allowed(streamed = false, promptTokens = 1331, rate = PrefixRate.NONE))
    // The native boundary travels with the timings; a warm-up reads it instead of counting a system-only render.
    check(GenerationTimings(1, 2, 3, 4).prefixBoundary == 0)
    check(GenerationTimings(1, 2, 3, 4, prefixBoundary = 1343).prefixBoundary == 1343)
    check(runCatching { GenerationTimings(1, 2, 3, 4, prefixBoundary = -1) }.isFailure) { "negative prefix boundary is refused" }
    println("Prefix cache checks passed: field codec, signature round trip, model tags, queue and streaming gates")
}
