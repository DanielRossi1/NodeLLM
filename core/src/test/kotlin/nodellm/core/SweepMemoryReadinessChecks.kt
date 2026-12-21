package nodellm.core

/** The thread sweep starts only when free RAM held above its computed requirement over a trailing window of real polls. */
fun main() {
    val mib = 1L shl 20
    // A large synthetic bench need keeps the original 2 GiB scenarios below (400 MiB minimum margin + 1648 MiB = 2048 MiB).
    val need = 1_648 * mib
    check(SweepMemoryReadiness.requiredBytes(need) == 2_048 * mib)
    check(SweepMemoryReadiness.requiredBytes(-1) == SweepMemoryReadiness.MIN_MARGIN_BYTES)

    // The margin scales with MemTotal: 400 MiB minimum, 5% above 8 GiB, and the unknown total gives the minimum.
    check(SweepMemoryReadiness.marginBytes(-1) == 400 * mib && SweepMemoryReadiness.marginBytes(5_400 * mib) == 400 * mib)
    check(SweepMemoryReadiness.marginBytes(16_384 * mib) in (819 * mib)..(820 * mib))
    check(SweepMemoryReadiness.marginBytes(16_384 * mib) > SweepMemoryReadiness.marginBytes(8_192 * mib))

    // Regression: a 5.4 GB phone with the model loaded keeps ~1.3 GB free; the default bench need no longer starves the sweep.
    val phone = SweepMemoryReadiness()
    val phoneTotal = 5_400 * mib
    val phoneNeed = SweepMemoryReadiness.BENCH_NEED_BYTES
    listOf(0L, 4_000L, 8_000L).forEach { check(!phone.observe(it, 1_237 * mib, phoneNeed, phoneTotal).ready) }
    val phoneReady = phone.observe(12_000, 1_237 * mib, phoneNeed, phoneTotal)
    check(phoneReady.ready && phoneReady.requiredBytes < 1_237 * mib) { phoneReady.describe() }

    // A genuinely low device still waits: 600 MiB free against the 656 MiB requirement.
    val starved = SweepMemoryReadiness()
    listOf(0L, 4_000L, 8_000L, 12_000L, 16_000L).forEach {
        val verdict = starved.observe(it, 600 * mib, phoneNeed, phoneTotal)
        check(!verdict.ready && (it < 12_000L || verdict.hold == SweepMemoryReadiness.Hold.BELOW_REQUIRED))
    }

    // Ready: 2.2 GiB, stable for 12 s with four polls, against 2 GiB required (1.5 GiB floor + 512 MiB bench).
    val stable = SweepMemoryReadiness()
    val steady = 2_252 * mib
    check(!stable.observe(0, steady, need).ready)
    check(!stable.observe(4_000, steady, need).ready)
    check(!stable.observe(8_000, steady, need).ready)
    val atTwelve = stable.observe(12_000, steady, need)
    check(atTwelve.ready && atTwelve.availableBytes == steady && atTwelve.requiredBytes == 2_048 * mib)

    // Not ready: 1.6 GiB is below the requirement however long it lasts.
    val low = SweepMemoryReadiness()
    listOf(0L, 4_000L, 8_000L, 12_000L, 16_000L).forEach { check(!low.observe(it, 1_638 * mib, need).ready) }

    // Not ready: 200 MiB lost in 12 s, although every reading is above the requirement.
    val falling = SweepMemoryReadiness()
    check(!falling.observe(0, 2_600 * mib, need).ready)
    check(!falling.observe(4_000, 2_533 * mib, need).ready)
    check(!falling.observe(8_000, 2_466 * mib, need).ready)
    check(!falling.observe(12_000, 2_400 * mib, need).ready)

    // The fall limit is 64 MiB per 10 s: exactly 64 MiB over 10 s passes, 65 MiB does not.
    val edge = SweepMemoryReadiness()
    check(!edge.observe(0, 2_300 * mib, need).ready)
    check(!edge.observe(4_000, 2_290 * mib, need).ready)
    check(!edge.observe(7_000, 2_280 * mib, need).ready)
    check(edge.observe(10_000, 2_236 * mib, need).ready)
    val steeper = SweepMemoryReadiness()
    check(!steeper.observe(0, 2_300 * mib, need).ready)
    check(!steeper.observe(4_000, 2_290 * mib, need).ready)
    check(!steeper.observe(7_000, 2_280 * mib, need).ready)
    check(!steeper.observe(10_000, 2_235 * mib, need).ready)

    // One good sample is never enough, nor three within the span.
    val single = SweepMemoryReadiness()
    check(!single.observe(0, steady, need).ready)
    check(!single.observe(12_000, steady, need).ready)
    val short = SweepMemoryReadiness()
    listOf(0L, 3_000L, 6_000L, 9_000L).forEach { check(!short.observe(it, steady, need).ready) }

    // Recovery: a dip to 1.6 GiB stays in the window until it ages out, then 2.2 GiB starts the sweep.
    val recovery = SweepMemoryReadiness()
    check(!recovery.observe(0, 1_638 * mib, need).ready)
    listOf(4_000L, 8_000L, 12_000L, 16_000L, 20_000L).forEach { check(!recovery.observe(it, steady, need).ready) }
    check(recovery.observe(32_000, steady, need).ready)

    // An unknown reading resets the window: the four polls before it no longer count.
    val unknown = SweepMemoryReadiness()
    listOf(0L, 4_000L, 8_000L, 12_000L).forEach { unknown.observe(it, steady, need) }
    val unknownVerdict = unknown.observe(16_000, -1, need)
    check(!unknownVerdict.ready && unknownVerdict.availableBytes == -1L)
    listOf(20_000L, 24_000L, 28_000L).forEach { check(!unknown.observe(it, steady, need).ready) }
    check(unknown.observe(32_000, steady, need).ready)

    // Clearing the window (a model load) also restarts the count.
    val cleared = SweepMemoryReadiness()
    listOf(0L, 4_000L, 8_000L, 12_000L).forEach { cleared.observe(it, steady, need) }
    cleared.clear()
    check(!cleared.observe(16_000, steady, need).ready)

    // Each wait names the condition that holds it; the hold reason follows the order of the rules.
    val unknownHold = SweepMemoryReadiness()
    check(unknownHold.observe(0, -1, need).hold == SweepMemoryReadiness.Hold.UNKNOWN_READING)
    val fewHold = SweepMemoryReadiness()
    check(fewHold.observe(0, steady, need).hold == SweepMemoryReadiness.Hold.TOO_FEW_SAMPLES)
    listOf(4_000L, 8_000L).forEach { fewHold.observe(it, steady, need) }
    check(fewHold.observe(12_000, steady, need).hold == SweepMemoryReadiness.Hold.NONE)
    val spanHold = SweepMemoryReadiness()
    listOf(0L, 3_000L, 6_000L, 9_000L).forEach { spanHold.observe(it, steady, need) }
    check(spanHold.observe(9_000, steady, need).hold == SweepMemoryReadiness.Hold.SPAN_TOO_SHORT)
    val belowHold = SweepMemoryReadiness()
    listOf(0L, 4_000L, 8_000L).forEach { belowHold.observe(it, 1_638 * mib, need) }
    check(belowHold.observe(12_000, steady, need).hold == SweepMemoryReadiness.Hold.BELOW_REQUIRED)
    val fallHold = SweepMemoryReadiness()
    listOf(0L to 2_600L, 4_000L to 2_533L, 8_000L to 2_466L, 12_000L to 2_400L).forEach { fallHold.observe(it.first, it.second * mib, need) }
    val fallVerdict = fallHold.observe(12_001, 2_400 * mib, need)
    check(fallVerdict.hold == SweepMemoryReadiness.Hold.FALLING_TOO_FAST && !fallVerdict.ready)
    check(fallVerdict.worstFallBytesPer10Seconds == 200L * mib * 10_000 / 12_001)

    // The diagnostics describe the window the verdict was decided on, and never change readiness.
    val diag = SweepMemoryReadiness()
    listOf(0L, 4_000L, 8_000L).forEach { diag.observe(it, steady, need) }
    val ready = diag.observe(12_000, steady, need)
    check(ready.hold == SweepMemoryReadiness.Hold.NONE && ready.windowSamples == 4 && ready.spanMillis == 12_000L && ready.newestAgeMillis == 0L)
    check(ready.worstFallBytesPer10Seconds == 0L)
    check(ready.describe() == "hold=NONE available=2252MiB required=2048MiB newestAge=0s window=4 samples/12s worstFall=0MiB/10s")

    // The wait log is written once per state change, and a memory wait repeats at most every 30 s.
    val log = SweepWaitLog()
    check(log.shouldLog(0, "memory-wait/TOO_FEW_SAMPLES", periodic = true))
    check(!log.shouldLog(5_000, "memory-wait/TOO_FEW_SAMPLES", periodic = true))
    check(log.shouldLog(10_000, "memory-wait/SPAN_TOO_SHORT", periodic = true))
    check(!log.shouldLog(39_999, "memory-wait/SPAN_TOO_SHORT", periodic = true))
    check(log.shouldLog(40_000, "memory-wait/SPAN_TOO_SHORT", periodic = true))
    val quiet = SweepWaitLog()
    check(quiet.shouldLog(0, "queued-requests", periodic = false))
    check(!quiet.shouldLog(60_000, "queued-requests", periodic = false))

    println("Sweep memory readiness checks passed: requirement, steady ready, low and falling rejected, fall edge, single sample, recovery, unknown reset, hold reasons, wait log throttle")
}
