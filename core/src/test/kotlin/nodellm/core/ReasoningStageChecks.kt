package nodellm.core

/** Follow-up steps of a Work run cap reasoning below the effort; the first step and the effort's own limits are unchanged. */
fun main() {
    // First step: the effort caps of the existing policy (rumination regression values) are unchanged.
    check(ReasoningBudget.tokens("high", 16384) == 1536 && ReasoningBudget.tokens("medium", 16384) == 1024 && ReasoningBudget.tokens("low", 16384) == 512) { "first step regression" }
    check(ReasoningBudget.tokens("high", 16384, stage = ReasoningStage.FIRST) == 1536) { "FIRST is the effort cap" }
    // Follow-up after a successful result: 256, and below the effort cap.
    check(ReasoningBudget.tokens("high", 16384, stage = ReasoningStage.AFTER_RESULT) == AFTER_RESULT_REASONING_CAP) { "after result is 256" }
    check(ReasoningBudget.tokens("medium", 16384, stage = ReasoningStage.AFTER_RESULT) == 256) { "medium after result is 256" }
    // Follow-up after a failure: 512, so a fix can be reasoned about.
    check(ReasoningBudget.tokens("high", 16384, stage = ReasoningStage.AFTER_FAILURE) == 512) { "after failure is 512" }
    check(ReasoningBudget.tokens("medium", 16384, stage = ReasoningStage.AFTER_FAILURE) == 512) { "medium after failure is 512" }
    // The user's low effort is never raised by a stage.
    check(ReasoningBudget.tokens("low", 16384, stage = ReasoningStage.AFTER_RESULT) == 256) { "low stays at most its cap" }
    check(ReasoningBudget.tokens("low", 16384, stage = ReasoningStage.AFTER_FAILURE) == 512) { "low after failure keeps 512" }
    // Stages never exceed the first-step budget for any effort and output size.
    for (effort in listOf("low", "medium", "high", "auto")) for (maximum in listOf(1, 64, 512, 4096, 16384)) for (weight in TurnWeight.entries) {
        val first = ReasoningBudget.tokens(effort, maximum, weight)
        for (stage in ReasoningStage.entries) check(ReasoningBudget.tokens(effort, maximum, weight, stage = stage) <= first) { "$effort $maximum $weight $stage raised the cap" }
    }
    // The answer share of a small output still applies after a stage.
    check(ReasoningBudget.tokens("high", 100, stage = ReasoningStage.AFTER_RESULT) == 50) { "answer half kept" }
    check(ReasoningBudget.tokens("high", 4096, TurnWeight.STANDARD, toolReserve = 1024, stage = ReasoningStage.AFTER_RESULT) == 256) { "tool reserve does not lift the stage cap" }
    println("Reasoning stage checks passed: first step unchanged, follow-up 256 after a result, 512 after a failure, never raised")
}
