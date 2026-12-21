package nodellm.core

/**
 * The context the master picks with the slider at Load. The user chooses the window; where the weights go (RAM or storage)
 * is decided by [LoadPlanner] for that window, so a preview row and the real load follow one rule.
 * Estimates only: the engine reports what it really allocated after the load.
 */
object ContextChoice {
    /** Smallest answer a chat turn can still get at the lowest window. */
    const val MINIMUM_OUTPUT = 256
    /** One short user message (counted in tokens) that must fit next to the fixed prompt. */
    const val SHORT_MESSAGE = 128
    const val STEP = 1024
    /** Below this window the slider moves in half steps. */
    const val FINE_BELOW = 4096
    const val FINE_STEP = 512
    /** Above this window the slider moves by [COARSE_STEP], above [HUGE] by [HUGE_STEP]: a 1M-token model stays under ~120 positions. */
    const val COARSE_FROM = 32768
    const val COARSE_STEP = 4096
    const val HUGE = 131072
    const val HUGE_STEP = 16384

    /** [MAPPED]: a dense model left in the file mapping (page cache, PLAIN_MMAP); [STREAMED]: block ring or expert mapping. */
    enum class Placement { RAM, MAPPED, STREAMED, IMPOSSIBLE }

    /** One slider position. Weights are split in what stays in RAM and what the loader streams; [reason] explains IMPOSSIBLE. */
    data class Row(val context: Int, val placement: Placement, val residentWeightsBytes: Long, val streamedWeightsBytes: Long,
                   val kvBytes: Long?, val marginBytes: Long, val budgetBytes: Long, val maximumTokens: Int, val reason: String?)

    /** [maximum] is the last window the loader will accept now (the trained length when everything fits); [rows] end there. */
    data class Choice(val minimum: Int, val maximum: Int, val default: Int, val minimumReason: String, val maximumReason: String,
                      val fixedPromptTokens: Int, val rows: List<Row>) {
        val canLoad: Boolean get() = rows.any { it.placement != Placement.IMPOSSIBLE }
    }

    /** Highest slider value: the model's trained length (n_ctx_train); only when the file does not declare it, the Automatic cap. */
    fun maximum(descriptor: ModelDescriptor): Int =
        minOf(RuntimeLimits.MAX_CONTEXT.toLong(), descriptor.contextLength ?: RuntimeLimits.AUTOMATIC_CONTEXT_CAP.toLong()).toInt()

    /** Lowest useful window: fixed prompt, the minimum answer and one short message, rounded up to [STEP]; never above [maximum]. */
    fun minimum(descriptor: ModelDescriptor, fixedPromptTokens: Int): Int {
        val need = fixedPromptTokens.toLong() + MINIMUM_OUTPUT + SHORT_MESSAGE
        val rounded = ((need + STEP - 1) / STEP * STEP).toInt()
        return minOf(rounded, maximum(descriptor))
    }

    private fun stepAfter(value: Int) = when { value < FINE_BELOW -> FINE_STEP; value < COARSE_FROM -> STEP; value < HUGE -> COARSE_STEP; else -> HUGE_STEP }

    /** Slider positions: half steps below [FINE_BELOW], then 1K, 4K above 32K and 16K above 128K, always ending at [max]. */
    fun steps(min: Int, max: Int): List<Int> {
        val values = ArrayList<Int>()
        var value = min
        while (value < max) { values += value; value += stepAfter(value) }
        values += max
        return values
    }

    /** Answer limit for a window: half of it, but never so much that the fixed prompt and one short message no longer fit. */
    fun outputFor(context: Int, fixedPromptTokens: Int, wanted: Int = context / 2): Int =
        maxOf(1, minOf(wanted, context - fixedPromptTokens - SHORT_MESSAGE))

    /** Sampling of a loaded model after its preset is saved: an Automatic preset follows the resident window with the same answer limit the load planned
     *  ([outputFor]); a manual preset keeps its own number. One rule for the load and for a save while loaded. */
    fun loadedGeneration(preset: ModelPreset, loadedContext: Int?, fixedPromptTokens: Int): SamplingSettings =
        if (preset.automatic && loadedContext != null) preset.generation.copy(maximumTokens = outputFor(loadedContext, fixedPromptTokens)) else preset.generation

    fun table(descriptor: ModelDescriptor, format: KvFormat, available: Long, total: Long, loaded: AutomaticLimits.Loaded?,
              fixedPromptTokens: Int, saved: Int? = null, streaming: Boolean = false): Choice {
        val trained = maximum(descriptor); val min = minimum(descriptor, fixedPromptTokens)
        val all = steps(min, trained).map { row(descriptor, format, available, total, loaded, fixedPromptTokens, it, streaming) }
        // The slider offers exactly the windows Load accepts: rows stop at the last one that runs (the first stays, to explain a refusal).
        val last = all.indexOfLast { it.placement != Placement.IMPOSSIBLE }
        val rows = if (last < 0) all.take(1) else all.take(last + 1)
        val max = rows.last().context
        val ok = rows.filter { it.placement != Placement.IMPOSSIBLE }
        val resident = rows.lastOrNull { it.placement == Placement.RAM }
        // Saved value (clamped to the range) first; else the largest window that keeps every weight in RAM; else the largest mapped one (much faster than the block ring); else the largest that runs.
        val default = saved?.let { value -> rows.lastOrNull { it.context <= value }?.context ?: min }
            ?: (resident ?: ok.lastOrNull { it.placement == Placement.MAPPED } ?: ok.lastOrNull())?.context ?: min
        return Choice(min, max, default, minimumReason(fixedPromptTokens), if (max < trained) ramReason(trained) else maximumReason(descriptor), fixedPromptTokens, rows)
    }

    private fun row(descriptor: ModelDescriptor, format: KvFormat, available: Long, total: Long, loaded: AutomaticLimits.Loaded?,
                    fixed: Int, context: Int, streaming: Boolean): Row {
        val kv = descriptor.kvBytes(context, format)
        val credit = loaded?.releasedBytes ?: 0L
        val output = outputFor(context, fixed)
        val plan = runCatching { LoadPlanner.plan(descriptor, format, available, total, loaded, false, context, streaming) }
        val resident = plan.getOrNull()?.takeIf { !it.streamed }
        val need = if (plan.isSuccess && resident == null) MemoryNeed.streamed(descriptor, context, format, available + credit) else null
        val mapped = need?.placement == WeightPlacement.MAPPED && descriptor.streamLayout?.mixture == false
        val margin = need?.computeBytes ?: ComputeBuffer.bytes(descriptor, context, WeightPlacement.RESIDENT, format.flashRequired)
        val kept = if (mapped) 0L else descriptor.streamLayout?.let { runCatching { it.requiredWeightsBytes }.getOrNull() }?.coerceIn(0L, descriptor.bytes) ?: 0L
        val weights = if (resident != null) descriptor.bytes else kept
        val placement = when { plan.isFailure -> Placement.IMPOSSIBLE; resident != null -> Placement.RAM; mapped -> Placement.MAPPED; else -> Placement.STREAMED }
        val budget = if (placement == Placement.RAM) ResidentBudget.bytes(available, total, credit) else available + credit
        return Row(context, placement, weights, descriptor.bytes - weights, kv, margin, budget, output, plan.exceptionOrNull()?.let { impossible(it, context, kv, kept, margin, budget) })
    }

    /** Names what this window needs when even streamed weights do not fit: sums in Long, so a 128K+ cache never overflows. */
    private fun impossible(failure: Throwable, context: Int, kv: Long?, weights: Long, margin: Long, budget: Long): String {
        kv ?: return failure.message ?: "Cannot run at this size."
        val need = kv + weights + margin
        return "At $context tokens the cache needs ${kv shr 20} MiB, the streamed plan keeps ${weights shr 20} MiB of weights and the runtime ${margin shr 20} MiB: " +
            "${need shr 20} MiB in total, against ${budget shr 20} MiB of free RAM. Choose a smaller context."
    }

    private fun ramReason(trained: Int) = "The largest window the free RAM allows now (placement, KV cache and compute buffer included); the model was trained for $trained tokens."

    private fun minimumReason(fixed: Int) = "Fixed instructions (system prompt, tools, skills) about $fixed tokens, " +
        "plus $MINIMUM_OUTPUT tokens for an answer and $SHORT_MESSAGE for one short message."

    internal fun maximumReason(descriptor: ModelDescriptor): String {
        val trained = descriptor.contextLength
        return when {
            trained == null -> "The file does not declare its trained context length; ${RuntimeLimits.AUTOMATIC_CONTEXT_CAP} tokens is assumed."
            trained <= RuntimeLimits.MAX_CONTEXT -> "The model's trained context length (n_ctx_train)."
            else -> "The engine's sanity ceiling (${RuntimeLimits.MAX_CONTEXT} tokens); the model was trained for $trained."
        }
    }
}
