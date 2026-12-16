package nodellm.core

/**
 * The warm-up measures the device as it runs: each finished chunk gives the rate of its decoded tokens, which sets the lock limit of
 * the next chunk. Interrupted or fully restored chunks measure nothing. Pure: the engine is a fake that returns the timings.
 */
fun main() {
    val chunk = PrefixWarmupSchedule.CHUNK_TOKENS

    // 1. Each finished chunk measures the device for the next one: 1024 decoded tokens at 8.8 tok/s give a ~145 s limit.
    val limits = mutableListOf<Long>()
    val measured = PrefixWarmupSchedule.run(2 * chunk, PrefixRate.NONE) { target, limit ->
        limits.add(limit)
        PrefixWarmupSchedule.Chunk(target, null, reusedTokens = target - chunk, prefillMillis = 116_364)
    }
    check(limits[0] == PrefixWarmupPolicy.FALLBACK_LIMIT_MILLIS) { "no measure yet: the fallback limit, got ${limits[0]}" }
    check(limits[1] in 145_000L..145_500L) { "the next chunk follows the measured 8.8 tok/s, got ${limits[1]}" }
    check(measured.rate == PrefixRate(chunk, 116_364) && measured.stopped == null) { "the final rate is the last measure, got ${measured.rate}" }

    // 2. An interrupted chunk measures nothing: the rate stays the one of the finished chunk before it.
    val interruptedLimits = mutableListOf<Long>()
    val interrupted = PrefixWarmupSchedule.run(2 * chunk, PrefixRate.NONE) { target, limit ->
        interruptedLimits.add(limit)
        if (target == chunk) PrefixWarmupSchedule.Chunk(target, null, 0, 116_364)
        else PrefixWarmupSchedule.Chunk(0, "time-limit", target - chunk, 900_000)
    }
    check(interrupted.rate == PrefixRate(chunk, 116_364) && interruptedLimits.size == 2) {
        "an interrupted chunk keeps the rate of the finished one, got ${interrupted.rate}"
    }
    check(interrupted.stopped == "time-limit" && interrupted.boundary == chunk) { "the saved chunk is kept with its stop" }

    // 3. A chunk that restored its whole target without decoding keeps the previous rate, whatever its time.
    val previous = PrefixRate(2949, 333_000)
    val restored = PrefixWarmupSchedule.run(2 * chunk, previous) { target, _ ->
        PrefixWarmupSchedule.Chunk(target, null, reusedTokens = target, prefillMillis = 3)
    }
    check(restored.rate == previous) { "a chunk that decoded nothing keeps the previous rate, got ${restored.rate}" }

    // 4. The warm-up's own rate is stored by the caller: an unmeasured run returns the input rate unchanged.
    check(PrefixWarmupSchedule.run(chunk, previous) { target, _ -> PrefixWarmupSchedule.Chunk(target, null) }.rate == previous) {
        "no finished chunk with a measure keeps the input rate"
    }
    println("Prefix warm-up measure checks passed: finished chunk sets the next limit, interrupted chunk records nothing")
}
