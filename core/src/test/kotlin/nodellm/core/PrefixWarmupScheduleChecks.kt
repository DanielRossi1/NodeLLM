package nodellm.core

import kotlin.math.abs

/**
 * Progressive warm-up against a fake engine that follows the native rules (native/prefix-progress.hpp and
 * prefix-snapshot-engine.cpp): a chunk restores a saved copy of the whole prefix when there is one, else the longest saved
 * chunk below its target; it decodes in 64-token batches, polls the stop reason at each batch edge, and saves its target
 * only when it finishes. The stop rules and the limits are the production ones.
 */
private class FakeEngine(private val boundary: Int, private val msPerToken: Int) {
    val saved = sortedSetOf<Int>()
    val limits = mutableListOf<Long>()
    var decoded = 0
    var requestAfter: Int? = null // a queued request appears once this many tokens were decoded

    fun chunk(target: Int, limitMillis: Long): PrefixWarmupSchedule.Chunk {
        limits.add(limitMillis)
        if (target < boundary && boundary in saved) return PrefixWarmupSchedule.Chunk(boundary, null)
        val planned = minOf(boundary, target)
        val reused = saved.filter { it <= planned }.maxOrNull() ?: 0
        if (planned <= reused) return PrefixWarmupSchedule.Chunk(planned, null)
        var spent = 0L
        var at = reused
        while (at < planned) {
            val requested = requestAfter?.let { decoded >= it } ?: false
            PrefixWarmupPolicy.stopReason(spent, modelChanged = false, switching = false, requested = requested, limitMillis = limitMillis)
                ?.let { return PrefixWarmupSchedule.Chunk(planned, it) }
            val count = minOf(BATCH_TOKENS, planned - at)
            at += count; decoded += count; spent += count.toLong() * msPerToken
        }
        saved.add(planned)
        return PrefixWarmupSchedule.Chunk(planned, null, reused, spent.toInt())
    }

    /** A user turn: restores the longest saved copy, decodes the rest and saves the whole prefix. Returns the tokens reused. */
    fun userTurn(): Int {
        val reused = if (boundary in saved) boundary else saved.filter { it <= boundary }.maxOrNull() ?: 0
        decoded += boundary - reused
        saved.add(boundary)
        return reused
    }

    private companion object { const val BATCH_TOKENS = 64 }
}

private fun warm(engine: FakeEngine, promptTokens: Int, rate: PrefixRate) =
    PrefixWarmupSchedule.run(promptTokens, rate) { target, limit -> engine.chunk(target, limit) }

/** Bonsai on the device: 2949 prompt tokens in 333 s (about 8.8 tok/s); the prefix is 2869 tokens. */
private const val PROMPT_TOKENS = 2949
private const val PREFILL_MILLIS = 333_000
private const val BOUNDARY = 2869
private const val MS_PER_TOKEN = 113
private val RATE = PrefixRate(PROMPT_TOKENS, PREFILL_MILLIS)

fun main() {
    check(PrefixWarmupSchedule.CHUNK_TOKENS == 1024)

    // 1. The lock limit follows the measured rate: halving the rate doubles the limit; a missing rate keeps the fallback.
    val slow = PrefixWarmupPolicy.chunkLimitMillis(PrefixWarmupSchedule.CHUNK_TOKENS, RATE)
    val fast = PrefixWarmupPolicy.chunkLimitMillis(PrefixWarmupSchedule.CHUNK_TOKENS, PrefixRate(PROMPT_TOKENS, PREFILL_MILLIS / 2))
    check(slow in 140_000L..150_000L) { "8.8 tok/s chunk limit is about 145 s, got $slow" }
    check(abs(slow.toDouble() / fast - 2.0) < 0.01) { "the limit scales inversely with the rate" }
    check(PrefixWarmupPolicy.chunkLimitMillis(PrefixWarmupSchedule.CHUNK_TOKENS, PrefixRate.NONE) == PrefixWarmupPolicy.FALLBACK_LIMIT_MILLIS)
    check(PrefixWarmupPolicy.chunkLimitMillis(PrefixWarmupSchedule.CHUNK_TOKENS, PrefixRate(PROMPT_TOKENS, 1)) == PrefixWarmupPolicy.MINIMUM_LIMIT_MILLIS)
    check(PrefixWarmupPolicy.chunkLimitMillis(PrefixWarmupSchedule.CHUNK_TOKENS, PrefixRate(1000, 10_000_000)) == PrefixWarmupPolicy.MAXIMUM_LIMIT_MILLIS)
    check(PrefixWarmupPolicy.stopReason(50_000, false, false, limitMillis = 40_000) == "time-limit")
    check(PrefixWarmupPolicy.stopReason(50_000, false, false) == null) { "the fallback limit is unchanged without a rate" }

    // 2. Interrupted warm-up resumes from the saved chunk: the second attempt decodes only what the first did not save.
    val interrupted = FakeEngine(BOUNDARY, MS_PER_TOKEN)
    interrupted.requestAfter = 1500
    val first = warm(interrupted, PROMPT_TOKENS, RATE)
    check(first.stopped == "request-queued" && first.boundary == 1024) { "a queued request stops the warm-up after its saved chunk" }
    check(interrupted.saved == setOf(1024)) { "only the finished chunk is saved, got ${interrupted.saved}" }
    check(interrupted.decoded == 1536) { "the stop lands on a batch edge after 1536 tokens, got ${interrupted.decoded}" }
    interrupted.requestAfter = null
    val decodedBefore = interrupted.decoded
    val second = warm(interrupted, PROMPT_TOKENS, RATE)
    check(second.stopped == null && second.boundary == BOUNDARY) { "the resumed warm-up completes the prefix" }
    check(interrupted.decoded - decodedBefore == BOUNDARY - 1024) { "resume decodes only the rest, got ${interrupted.decoded - decodedBefore}" }
    check(interrupted.saved == setOf(1024, 2048, BOUNDARY))

    // 3. A warm disk cache with the whole prefix saved is served at once, as before: nothing is decoded.
    val warmCache = FakeEngine(BOUNDARY, MS_PER_TOKEN)
    warmCache.saved.add(BOUNDARY)
    val served = warm(warmCache, PROMPT_TOKENS, RATE)
    check(served.stopped == null && served.boundary == BOUNDARY && warmCache.decoded == 0 && warmCache.limits.size == 1) { "a saved whole prefix is reused" }

    // 4. A user turn cancels the warm-up at a batch edge, keeps the saved chunks, and reuses the longest one.
    val busy = FakeEngine(BOUNDARY, MS_PER_TOKEN)
    busy.requestAfter = 1500
    val cancelled = warm(busy, PROMPT_TOKENS, RATE)
    check(cancelled.stopped == "request-queued" && busy.saved == setOf(1024)) { "the warm-up stops for the user turn with its chunk kept" }
    check(busy.decoded % 64 == 0) { "the warm-up stops at a batch edge" }
    check(busy.userTurn() == 1024 && busy.saved == setOf(1024, BOUNDARY)) { "the user turn reuses the saved chunk and saves the prefix" }

    // 5. A chunk over its rate-derived limit stops at a batch edge and saves nothing from that chunk.
    val optimistic = FakeEngine(BOUNDARY, MS_PER_TOKEN)
    val timed = warm(optimistic, PROMPT_TOKENS, PrefixRate(PROMPT_TOKENS, 100_000))
    val limit = optimistic.limits.first()
    check(timed.stopped == "time-limit" && timed.boundary == 0 && optimistic.saved.isEmpty()) { "an over-limit chunk is not saved" }
    check(optimistic.decoded % 64 == 0 && optimistic.decoded * MS_PER_TOKEN > limit && (optimistic.decoded - 64) * MS_PER_TOKEN <= limit) {
        "the time limit stops at the first batch edge past it"
    }
    // 6. A chunk the engine could not save (boundary 0, e.g. a sliding window shorter than the target) is a stop, not a completion.
    val unsaveable = PrefixWarmupSchedule.run(PROMPT_TOKENS, RATE) { target, _ ->
        if (target == PrefixWarmupSchedule.CHUNK_TOKENS) PrefixWarmupSchedule.Chunk(target, null) else PrefixWarmupSchedule.Chunk(0, null)
    }
    check(unsaveable.stopped == PrefixWarmupSchedule.NOT_SAVED && unsaveable.boundary == PrefixWarmupSchedule.CHUNK_TOKENS) {
        "the first saved chunk is kept and the warm-up stops, got ${unsaveable.boundary} ${unsaveable.stopped}"
    }
    val firstUnsaveable = PrefixWarmupSchedule.run(PROMPT_TOKENS, RATE) { _, _ -> PrefixWarmupSchedule.Chunk(0, null) }
    check(firstUnsaveable.stopped == PrefixWarmupSchedule.NOT_SAVED && firstUnsaveable.boundary == 0) { "no chunk saved, the warm-up stops" }
    // 7. Low memory before a chunk starts: the saved chunks are kept, the chunk is not started, and the warm-up stops (never loops).
    var attempts = 0
    val starved = PrefixWarmupSchedule.run(PROMPT_TOKENS, RATE) { target, _ ->
        attempts++
        if (target == 2 * PrefixWarmupSchedule.CHUNK_TOKENS) PrefixWarmupSchedule.Chunk(0, PrefixWarmupPolicy.LOW_MEMORY)
        else PrefixWarmupSchedule.Chunk(target, null)
    }
    check(starved.stopped == PrefixWarmupPolicy.LOW_MEMORY && starved.boundary == PrefixWarmupSchedule.CHUNK_TOKENS && attempts == 2) {
        "low memory keeps the saved chunk and stops, got ${starved.boundary} ${starved.stopped} after $attempts attempts"
    }
    attempts = 0
    val always = PrefixWarmupSchedule.run(PROMPT_TOKENS, RATE) { _, _ -> attempts++; PrefixWarmupSchedule.Chunk(0, PrefixWarmupPolicy.LOW_MEMORY) }
    check(always.stopped == PrefixWarmupPolicy.LOW_MEMORY && always.boundary == 0 && attempts == 1) { "no chunk saved: one attempt, no loop" }
    check(PrefixWarmupPolicy.lowMemory(PrefixWarmupPolicy.MEMORY_RESERVE_BYTES - 1) && !PrefixWarmupPolicy.lowMemory(PrefixWarmupPolicy.MEMORY_RESERVE_BYTES)) {
        "the chunk start rule is strict below the reserve"
    }
    // The first poll of a cold chunk judges memory before any batch; a warm restore never polls, so it is not held back.
    check(PrefixWarmupPolicy.stopReason(0, false, false, memoryLow = true) == PrefixWarmupPolicy.LOW_MEMORY) { "low memory stops the chunk" }
    check(PrefixWarmupPolicy.stopReason(0, false, false, memoryLow = false) == null) { "enough memory keeps the chunk going" }
    check(PrefixWarmupPolicy.stopReason(0, true, false, memoryLow = true) == "model-changed") { "a model change keeps its own reason" }
    check(PrefixWarmupPolicy.stoppedLine(PrefixWarmupPolicy.LOW_MEMORY, 1024).contains("not an error")) { "a low-memory stop is not an error" }

    // A device that is busy at the start is waited for (not skipped); a wait that never ends gives up at the limit; a model change ends it.
    var clock = 0L; var polls = 0
    val sleep = { millis: Long -> clock += millis }
    check(PrefixWarmupPolicy.awaitIdle({ polls++ < 3 }, { true }, { clock }, sleep, 200) == null && clock == 600L) { "busy at the start, idle after three polls: warm-up proceeds" }
    clock = 0L
    check(PrefixWarmupPolicy.awaitIdle({ true }, { true }, { clock }, sleep, 200, limitMillis = 1_000) == PrefixWarmupPolicy.IDLE_WAIT_TIMEOUT && clock == 1_000L) { "a never-idle device ends the wait at the limit" }
    check(PrefixWarmupPolicy.awaitIdle({ true }, { false }, { clock }, sleep, 200) == "model-changed") { "a changed model ends the wait" }
    check(PrefixWarmupPolicy.awaitIdle({ false }, { true }, { clock }, sleep, 200) == null) { "an idle device does not wait" }

    println("Prefix warm-up schedule checks passed: rate-derived limit, resume from saved chunk, whole-cache reuse, user turn cancel")
}
