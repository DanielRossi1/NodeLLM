package nodellm.core

/**
 * Reasoning tokens allowed before the engine closes the model's reasoning block, so an answer always follows.
 * Caps come from MiniCPM5 measurements on the target (16 October): completed high-effort reasoning stayed under
 * ~1600 tokens, runaway reasoning exceeded 4096 without an answer; on 16 October a high-effort run ruminated for
 * 2000+ words (58 "Wait", no action). They bound time, not quality: past the cap the model must answer or act.
 * A [TurnWeight.SHORT] turn gets a third of the cap (at least [SHORT_FLOOR]): a greeting or small talk rarely needs more.
 */
object ReasoningBudget {
    /** Cap of the lowest effort: also the smallest answer automatic windows keep (see [AutomaticLimits.MINIMUM_USEFUL_ANSWER]). */
    const val LOWEST_CAP = 512
    private val caps = mapOf("low" to LOWEST_CAP, "medium" to 1024, "high" to 1536, "auto" to 1536)
    const val SHORT_FLOOR = 192

    /** Room a complete tool call needs after reasoning; the answer reserve is raised to it when a step may call tools. */
    const val TOOL_CALL_RESERVE = 1024

    /** [stage] lowers the effort's cap for follow-up steps of a Work run (see [ReasoningStage]); it never raises it. */
    fun tokens(effort: String, maximumTokens: Int, weight: TurnWeight = TurnWeight.STANDARD, toolReserve: Int = 0, stage: ReasoningStage = ReasoningStage.FIRST): Int {
        require(maximumTokens >= 1) { "Output limit must be positive" }
        val effortCap = caps[effort] ?: throw IllegalArgumentException("Unknown thinking effort")
        val full = minOf(effortCap, stage.cap ?: effortCap)
        val cap = minOf(full, if (weight == TurnWeight.SHORT) maxOf(SHORT_FLOOR, full / 3) else full)
        // Keep room for the answer: half of a small output, up to 2048 tokens of a large one.
        val answer = maxOf(minOf(maximumTokens / 2, 2048), minOf(toolReserve, maximumTokens - 1))
        return maxOf(1, minOf(cap, maximumTokens - answer))
    }
}
