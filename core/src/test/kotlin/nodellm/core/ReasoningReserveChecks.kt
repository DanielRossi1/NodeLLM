package nodellm.core

/** Tool steps keep room for one complete call after reasoning; chat budgets without a reserve are unchanged. */
fun main() {
    check(ReasoningBudget.TOOL_CALL_RESERVE == 1024)
    // Chat (no reserve) keeps the previous split exactly.
    check(ReasoningBudget.tokens("high", 512) == 256 && ReasoningBudget.tokens("high", 1536) == 768 && ReasoningBudget.tokens("high", 4096) == 1536)
    // Large tool steps already leave a call's room; the reserve changes nothing there.
    check(ReasoningBudget.tokens("high", 4096, toolReserve = 1024) == 1536)
    // Small tool steps: the answer share is raised to the reserve, so reasoning shrinks to leave a complete call.
    for (maximum in listOf(1536, 2048, 4096, 16384)) {
        val reasoning = ReasoningBudget.tokens("high", maximum, toolReserve = 1024)
        check(reasoning >= 1 && reasoning <= maximum - 1024) { "reserve left too little for a call at $maximum: $reasoning" }
    }
    check(ReasoningBudget.tokens("high", 1536, toolReserve = 1024) == 512)
    check(ReasoningBudget.tokens("low", 1024, toolReserve = 1024) == 1) { "no reasoning room when the whole step is the call" }
    // Forced call step: thinking stays on, reasoning is capped at 64 even for a short turn or a large output.
    check(ReasoningBudget.tokens("high", 4096, stage = ReasoningStage.FORCED_CALL, toolReserve = 1024) == FORCED_CALL_REASONING_CAP)
    check(ReasoningBudget.tokens("high", 4096, TurnWeight.SHORT, stage = ReasoningStage.FORCED_CALL) == FORCED_CALL_REASONING_CAP)
    check(ReasoningBudget.tokens("medium", 4096, TurnWeight.SHORT) == 341) { "short floor unchanged for the first step" }
    println("Reasoning reserve checks passed: chat split unchanged, tool steps keep at least 1024 tokens for the call after reasoning")
}
