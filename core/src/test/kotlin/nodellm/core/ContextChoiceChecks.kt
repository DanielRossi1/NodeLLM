package nodellm.core

/** Slider range, minimum, default and preview rows of [ContextChoice]; every row must equal the loader's own plan. */
fun main() {
    val mib = 1L shl 20
    val fixed = 1204
    val total = 5_200_000_000L
    val format = KvFormat.symmetric(KvCacheMode.F16)
    fun table(d: ModelDescriptor, available: Long, saved: Int? = null) = ContextChoice.table(d, format, available, total, null, fixed, saved)
    val dense = ModelDescriptor("llama", "Dense", "Q4_K_M", listOf("text"), 32768, 1_280_000_000L, layers = 24, keyDimensions = 128, valueDimensions = 128, kvHeads = 2,
        streamLayout = StreamLayout(fixedBytes = 200 * mib, largestBlockBytes = 40 * mib, nonExpertBytes = 0, mixture = false))
    val moe = ModelDescriptor("minicpm5_moe", "MiniCPM5-15B-A2.5B", "Q4_K_M", listOf("text"), 32768, 9_115_883_936L, layers = 28, keyDimensions = 128, valueDimensions = 128, kvHeads = 2,
        streamLayout = StreamLayout(fixedBytes = 369_754_112L, largestBlockBytes = 344_617_600L, nonExpertBytes = 904_315_776L, mixture = true))
    val huge = dense.copy(name = "Huge", bytes = 12_000_000_000L, contextLength = 32768)

    // Range: minimum from the measured fixed prompt, in whole steps; maximum is the model length within the engine limit.
    check(ContextChoice.minimum(dense, fixed) == 2048) { "min ${ContextChoice.minimum(dense, fixed)}" }
    check(ContextChoice.minimum(dense, 0) == 1024 && ContextChoice.minimum(dense, 3000) == 4096)
    check(ContextChoice.minimum(dense.copy(contextLength = 1024), 3000) == 1024) { "minimum never above the model maximum" }
    // The slider ends at the model's own n_ctx_train, not at an engine constant; only a sanity ceiling and a missing declaration clamp it.
    check(ContextChoice.maximum(dense) == 32768 && ContextChoice.maximum(dense.copy(contextLength = 131072)) == 131072 && ContextChoice.maximum(dense.copy(contextLength = 6000)) == 6000)
    check(ContextChoice.maximum(dense.copy(contextLength = 524288)) == 524288 && ContextChoice.maximum(dense.copy(contextLength = 4_000_000)) == RuntimeLimits.MAX_CONTEXT)
    check(ContextChoice.maximum(dense.copy(contextLength = null)) == RuntimeLimits.AUTOMATIC_CONTEXT_CAP) { "undeclared length keeps the Automatic cap" }
    check(ContextChoice.maximumReason(dense.copy(contextLength = 131072)).contains("n_ctx_train") && ContextChoice.maximumReason(dense.copy(contextLength = 4_000_000)).contains("4000000"))
    val steps = ContextChoice.steps(1024, 32768)
    check(steps.first() == 1024 && steps.last() == 32768 && steps.zipWithNext().all { (a, b) -> b - a == if (a < 4096) 512 else 1024 }) { "steps $steps" }
    val long = ContextChoice.steps(2048, 1_048_576)
    check(long.last() == 1_048_576 && long.size < 120 && long.zipWithNext().all { (a, b) -> b > a && b - a <= 16384 } && 131072 in long && 65536 in long) { "long steps ${long.size}" }
    check(ContextChoice.steps(2048, 6000).last() == 6000)
    check(ContextChoice.outputFor(2048, fixed) >= ContextChoice.MINIMUM_OUTPUT && ContextChoice.outputFor(2048, fixed) == 2048 - fixed - 128 && ContextChoice.outputFor(32768, fixed) == 16384)

    // (a) Small dense model, about 3.5 GB free: all in RAM up to a large context; the default is the largest all-RAM window.
    val a = table(dense, 3500 * mib)
    val aRam = a.rows.filter { it.placement == ContextChoice.Placement.RAM }
    check(a.minimum == 2048 && a.maximum == 32768 && aRam.size >= a.rows.size / 2 && a.default == aRam.last().context && a.canLoad) { "a: ${a.default} ${aRam.size}" }
    check(aRam.all { it.streamedWeightsBytes == 0L && it.residentWeightsBytes == dense.bytes })
    check(table(dense, 3500 * mib, saved = 4096).default == 4096 && table(dense, 3500 * mib, saved = 900).default == 2048)

    // (b) MiniCPM-like mixture: the minimum already streams; the maximum is the engine limit, within the KV budget.
    val b = table(moe, 3000 * mib)
    check(b.rows.first().placement == ContextChoice.Placement.STREAMED && b.rows.none { it.placement == ContextChoice.Placement.RAM }) { "b placement" }
    check(b.default == 32768 && b.maximum == 32768 && b.rows.first().residentWeightsBytes == 904_315_776L && b.rows.first().streamedWeightsBytes == moe.bytes - 904_315_776L) { "b ${b.default}" }
    check(b.rows.all { it.maximumTokens >= ContextChoice.MINIMUM_OUTPUT })
    val bTight = table(moe, 2300 * mib)
    check(bTight.canLoad && bTight.default in 2048 until 32768 && bTight.maximum < 32768 && bTight.rows.last().context == bTight.maximum && bTight.rows.last().placement != ContextChoice.Placement.IMPOSSIBLE) { "b tight ${bTight.default}" }
    check(!table(moe, 1500 * mib).canLoad)

    // Trained length beyond the old 32K engine cap: 131072 rows exist; those whose KV (plus streamed weights and margin) exceed the RAM are impossible, with Long sums.
    val moe131 = moe.copy(contextLength = 131072)
    val big = table(moe131, 3000 * mib)
    check(big.maximum < 131072 && big.rows.last().context == big.maximum && big.rows.any { it.context == 8192 } && big.maximum >= 32768) { "big range ${big.maximum}" }
    check(big.rows.last().placement != ContextChoice.Placement.IMPOSSIBLE && big.maximumReason.contains("free RAM")) { "the slider ends at the last window that loads: ${big.maximumReason}" }
    check(big.rows.first().placement == ContextChoice.Placement.STREAMED && big.canLoad && big.default <= big.maximum && big.default >= 32768) { "big default ${big.default}" }
    val roomy = table(moe131, 8192 * mib); check(roomy.rows.none { it.placement == ContextChoice.Placement.IMPOSSIBLE } && roomy.default == 131072)
    val million = dense.copy(contextLength = 1_048_576); val milKv = million.kvBytes(1_048_576)!!
    val millionTable = table(million, 3500 * mib)
    check(milKv > Int.MAX_VALUE.toLong() * 4 && millionTable.maximum < 1_048_576 && millionTable.rows.last().placement != ContextChoice.Placement.IMPOSSIBLE) { "1M window must not overflow" }

    // (c) Dense model larger than RAM: streamed from the first step.
    val c = table(huge, 3000 * mib)
    check(c.rows.first().placement == ContextChoice.Placement.STREAMED && c.default == c.rows.last { it.placement != ContextChoice.Placement.IMPOSSIBLE }.context)

    // Preview equals the loader: each row's placement and refusal are the plan of the same inputs.
    for ((descriptor, available) in listOf(dense to 3500 * mib, moe to 2300 * mib, huge to 3000 * mib)) for (row in table(descriptor, available).rows) {
        val plan = runCatching { LoadPlanner.plan(descriptor, format, available, total, null, false, row.context, false) }
        check((plan.getOrNull()?.streamed) == when (row.placement) { ContextChoice.Placement.RAM -> false; ContextChoice.Placement.STREAMED -> true; else -> null }) { "row ${row.context} vs plan" }
        check((row.reason != null) == plan.isFailure) { "reason ${row.context}" }
    }
    // Automatic output never takes the room of the fixed prompt: the planner reserves it, and the minimum keeps a useful answer.
    val lowPlan = LoadPlanner.plan(dense, format, 3500 * mib, total, null, true, 2048, false, fixed)
    check(lowPlan.maximumTokens == ContextChoice.outputFor(lowPlan.context, fixed) && lowPlan.maximumTokens!! >= AutomaticLimits.MINIMUM_USEFUL_ANSWER) { "reserve $lowPlan" }
    check(ContextChoice.outputFor(2048, fixed) == 2048 - fixed - ContextChoice.SHORT_MESSAGE && ContextChoice.outputFor(2048, 0) == 1024) { "output reserve" }
    check(LoadPlanner.plan(dense, format, 3500 * mib, total, null, false, 2048, false, fixed).maximumTokens == null) { "manual keeps its own limit" }
    check(FixedPrompt.estimate(listOf("x".repeat(3500))) == FixedPrompt.TEMPLATE_TOKENS + 1000 && FixedPrompt.estimate(emptyList(), 2) == FixedPrompt.TEMPLATE_TOKENS + 2 * FixedPrompt.TOOL_TEMPLATE_TOKENS) { "fixed prompt estimate" }
    println("Context choice checks passed: range, minimum from the fixed prompt, steps, defaults for dense/mixture/huge, preview equals the planner")
}
