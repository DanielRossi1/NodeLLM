package nodellm.core

/** Automatic windows hold the node's own instructions (fixed prompt) plus a useful answer; see docs/automatic-limits.md. */
fun main() {
    val mib = 1L shl 20
    val streamLayout = StreamLayout(fixedBytes = 200 * mib, largestBlockBytes = 40 * mib, nonExpertBytes = 0, mixture = false)
    val model = ModelDescriptor("llama", "MiniCPM5", "Q4_K_M", listOf("text"), 131072, 1_561_318_368L,
        layers = 42, keyDimensions = 128, valueDimensions = 128, kvHeads = 2, streamLayout = streamLayout)
    val total = 5_200_000_000L
    // Default master chat prefix, proxy count 2,821 tokens (docs/system-prompt-plan.md); a 1,204-token prefix is the host stand-in.
    val fixed = 2801
    val ok = 1204

    // Floor: the prefix, a useful answer (512) and one short message, rounded up to the step; the 2048 floor stays for small prefixes.
    check(AutomaticLimits.MINIMUM_USEFUL_ANSWER == 512 && AutomaticLimits.minimumContext(0) == AutomaticLimits.MINIMUM_CONTEXT) { "floor constants" }
    check(AutomaticLimits.minimumContext(ok) == AutomaticLimits.MINIMUM_CONTEXT) { "1204 tokens keep 2048: ${AutomaticLimits.minimumContext(ok)}" }
    check(AutomaticLimits.minimumContext(fixed) == 4096) { "2801 tokens need 4096: ${AutomaticLimits.minimumContext(fixed)}" }

    // Regression: the RAM-starved case used to pick 2048 with an answer reserve of one token (every chat turn then failed).
    // The answer limit now keeps at least the useful minimum, and the floor is the prefix-driven window.
    val compute = AutomaticLimits.compute(model, KvCacheMode.F16, 1100 * mib, null, totalBytes = total, fixedPromptTokens = fixed)
    check(compute.contextSize >= 4096 || compute.fits == false) { "no 2048 window below the prefix: $compute" }
    check(compute.maximumTokens >= AutomaticLimits.MINIMUM_USEFUL_ANSWER || compute.fits == false) { "answer room: $compute" }
    val sized = AutomaticLimits.compute(model, KvCacheMode.F16, 8192 * mib, null, totalBytes = total, fixedPromptTokens = fixed)
    check(sized.maximumTokens == ContextChoice.outputFor(sized.contextSize, fixed) && sized.maximumTokens >= AutomaticLimits.MINIMUM_USEFUL_ANSWER) { "$sized" }

    // Automatic plans: every success keeps the floor and a useful answer; every failure names the cause.
    for (free in (600L..3000L step 100L).map { it * mib }) {
        val plan = runCatching { LoadPlanner.plan(model, KvCacheMode.F16, free, total, null, true, AutomaticLimits.MINIMUM_CONTEXT, false, fixed) }
        plan.onSuccess { p ->
            check(p.context >= AutomaticLimits.minimumContext(fixed) && p.maximumTokens!! >= AutomaticLimits.MINIMUM_USEFUL_ANSWER) { "${free / mib} MiB: $p" }
        }.onFailure { error ->
            check(error.message!!.contains("Not enough free RAM")) { "${free / mib} MiB refusal: ${error.message}" }
        }
    }
    // Unsupported window: the model's own window cannot hold the instructions, so the refusal names the model and the prefix.
    val short = model.copy(contextLength = 2048)
    check(AutomaticLimits.compute(short, KvCacheMode.F16, 8192 * mib, null, totalBytes = total, fixedPromptTokens = fixed).fits == false) { "short window" }
    val refused = runCatching { LoadPlanner.plan(short, KvCacheMode.F16, 8192 * mib, total, null, true, 2048, false, fixed) }.exceptionOrNull()
    check(refused != null && refused.message!!.contains("window of 2048 tokens") && refused.message!!.contains("longer context")) { "refusal: ${refused?.message}" }
    check(LoadPlanner.plan(short, KvCacheMode.F16, 8192 * mib, total, null, true, 2048, false, ok).context == 2048) { "a small prefix still fits 2048" }

    // Manual windows keep the user's choice; below the room the instructions need they get a notice, never a silent change.
    val manualSmall = LoadPlanner.plan(model, KvCacheMode.F16, 4096 * mib, total, null, false, 2048, false, fixed)
    check(manualSmall.context == 2048 && manualSmall.maximumTokens == null && manualSmall.notice != null && manualSmall.notice!!.contains("2048 tokens")) { "manual notice: $manualSmall" }
    val manualRoomy = LoadPlanner.plan(model, KvCacheMode.F16, 4096 * mib, total, null, false, 8192, false, fixed)
    check(manualRoomy.context == 8192 && manualRoomy.notice == null) { "manual 8192 has no notice: $manualRoomy" }
    check(LoadPlanner.plan(model, KvCacheMode.F16, 4096 * mib, total, null, false, 2048, false).notice == null) { "no prefix known: no notice" }

    println("Instructions floor checks passed: prefix-driven minimum, answer room, refusal naming the cause, manual notice")
}
