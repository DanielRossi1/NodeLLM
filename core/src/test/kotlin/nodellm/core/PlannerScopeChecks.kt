package nodellm.core

/** The load planner end to end: the automatic maximum, the in-RAM / streamed choice and the manual refusal use one rule. */
fun main() {
    val mib = 1L shl 20
    val total = 5_200_000_000L
    fun plan(descriptor: ModelDescriptor, available: Long, automatic: Boolean = true, context: Int = 2048, cache: KvCacheMode = KvCacheMode.F16, totalRam: Long = total) =
        LoadPlanner.plan(descriptor, cache, available, totalRam, null, automatic, context, false)
    val dense = ModelDescriptor("llama", "Dense", "Q4_K_M", listOf("text"), 131072, 1_561_318_368, layers = 42, keyDimensions = 128, valueDimensions = 128, kvHeads = 2,
        streamLayout = StreamLayout(fixedBytes = 200 * mib, largestBlockBytes = 40 * mib, nonExpertBytes = 0, mixture = false))
    val moe = ModelDescriptor("minicpm5_moe", "MiniCPM5-15B-A2.5B", "Q4_K_M", listOf("text"), 524288, 9_115_883_936L, layers = 28, keyDimensions = 128, valueDimensions = 128, kvHeads = 2,
        streamLayout = StreamLayout(fixedBytes = 369_754_112L, largestBlockBytes = 344_617_600L, nonExpertBytes = 904_315_776L, mixture = true))

    // Small model, plenty of RAM: fully in RAM at the model/engine ceiling, never streamed.
    val small = dense.copy(bytes = 600_000_000L, contextLength = 40960, layers = 24, kvHeads = 2)
    val full = plan(small, 6000 * mib, totalRam = 12_000_000_000L)
    check(!full.streamed && full.context == 32768 && full.notice == null) { "small: $full" }
    // The trained length is a ceiling: a 6000-token model is never given more.
    check(plan(small.copy(contextLength = 6000), 6000 * mib, totalRam = 12_000_000_000L).context == 6000)
    // The context is the largest multiple of 1024 that fits, and one step more does not fit.
    val tight = plan(dense, 1800 * mib, totalRam = 12_000_000_000L)
    val kvAfter = dense.kvBytes(tight.context + AutomaticLimits.CONTEXT_STEP)!!
    check(!tight.streamed && tight.context % 1024 == 0 && dense.descriptorBytes() + kvAfter + RuntimeLimits.RUNTIME_MARGIN_BYTES > ResidentBudget.bytes(1800 * mib, 12_000_000_000L)) { "tight: $tight" }

    // MiniCPM5-15B-like mixture on a 5.2 GB phone: weights cannot be resident, so they stream and the context reaches the ceiling.
    val moePlan = plan(moe, 3000 * mib)
    check(moePlan.streamed && moePlan.context == 32768 && moePlan.notice == LoadPlanner.STREAMED_NOTICE && moePlan.maximumTokens == 16384) { "moe: $moePlan" }
    // Less free RAM gives a smaller streamed context, still computed from the same numbers (never the file size).
    val moeLess = plan(moe, 2300 * mib)
    check(moeLess.streamed && moeLess.context in 2048 until 32768 && moeLess.context % 1024 == 0) { "moe less: $moeLess" }
    check(plan(moe, 2300 * mib).context == AutomaticLimits.compute(moe, KvCacheMode.F16, 2300 * mib, null, streamed = true).contextSize) { "one rule" }

    // Dense model larger than RAM: streamed, with the same context the streamed limits give.
    val huge = dense.copy(bytes = 12_000_000_000L)
    val hugePlan = plan(huge, 3000 * mib)
    check(hugePlan.streamed && hugePlan.context == AutomaticLimits.compute(huge, KvCacheMode.F16, 3000 * mib, null, streamed = true).contextSize) { "huge: $hugePlan" }

    // A resident plan that already reaches RESIDENT_ENOUGH is kept even though streaming would allow more.
    val keep = plan(dense, 2400 * mib)
    check(!keep.streamed && keep.context >= LoadPlanner.RESIDENT_ENOUGH) { "keep resident: $keep" }

    // Manual context above the RAM maximum: streamed when only streaming fits, refused with the numbers when nothing fits.
    val manualStream = plan(dense, 3000 * mib, automatic = false, context = 32768)
    check(manualStream.streamed && manualStream.context == 32768 && manualStream.maximumTokens == null && manualStream.notice != null) { "manual streamed: $manualStream" }
    val refused = runCatching { plan(moe, 1900 * mib, automatic = false, context = 32768) }.exceptionOrNull()
    check(refused is IllegalStateException && "even with streamed weights" in refused.message!!) { "manual refusal: $refused" }
    println("Planner scope checks passed: small model in RAM at the ceiling, mixture streamed at 32768, dense larger than RAM streamed, one rule, manual above the maximum")
}

private fun ModelDescriptor.descriptorBytes(): Long = bytes
