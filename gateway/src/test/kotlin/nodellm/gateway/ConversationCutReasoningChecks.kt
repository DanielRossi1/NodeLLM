package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.atomic.AtomicInteger

private const val CUT = "Let me think step by step about the multiplication of six by seven and consider whether"
private const val PROMPT = "Please carefully work out the following problem and explain the reasoning in detail: what is the product of six and seven, " +
    "and why does that hold for integers in general? Provide a rigorous derivation."

/** A step whose output ends (LENGTH) inside its reasoning block resumes with thinking off, whatever opened the block and whether tools are offered. */
private fun resumes(prefilled: Boolean, tools: List<String>) {
    ConversationFixture(prefilled = prefilled).use { fixture ->
        val turn = AtomicInteger()
        fixture.answer = { _, _ ->
            if (turn.getAndIncrement() == 0) { fixture.finishReason = FinishReason.LENGTH; (if (prefilled) "" else "<think>") + CUT }
            else { fixture.finishReason = FinishReason.STOP; "The product is 42." }
        }
        val id = fixture.conversations.submit(fixture.first, GenerationRequest(listOf(ChatMessage("user", PROMPT)), "fixture",
            GenerationParameters(2048, 0.0, thinkingEffort = "high", approvalMode = "auto_allowed")), tools)["id"] as String
        val terminal = fixture.terminal(id)
        val label = "prefilled=$prefilled tools=$tools"
        check(terminal["reasoningPrefilled"].asBoolean == prefilled) { "$label: the run must record the template prefill: $terminal" }
        check(terminal["state"].asString == "COMPLETED" && terminal["output"].asString == "The product is 42.") { "$label: the reasoning must not become the answer: $terminal" }
        check(fixture.turns.size == 2 && fixture.turns[1].second.thinkingEffort == "low") { "$label: one resume with thinking off, got ${fixture.turns.map { it.second.thinkingEffort }}" }
        val events = terminal["events"].asJsonArray.map { it.asJsonObject["type"].asString }
        check("reasoning_resumed" in events && "tool_rejected" !in events) { "$label: a cut reasoning is a resume, not a malformed call: $events" }
        check(terminal["reasoning"].asJsonArray.any { it.asString.contains("step by step") }) { "$label: the cut reasoning stays visible as reasoning: ${terminal["reasoning"]}" }
    }
}

/** With no output left to resume, the run says it stopped during reasoning, never shows the reasoning as the answer or blames a tool call. */
private fun failsHonestly(prefilled: Boolean, tools: List<String>) {
    ConversationFixture(prefilled = prefilled).use { fixture ->
        fixture.finishReason = FinishReason.LENGTH
        fixture.answer = { _, _ -> (if (prefilled) "" else "<think>") + CUT }
        val id = fixture.conversations.submit(fixture.first, GenerationRequest(listOf(ChatMessage("user", PROMPT)), "fixture",
            GenerationParameters(64, 0.0, thinkingEffort = "high", approvalMode = "auto_allowed")), tools)["id"] as String
        val terminal = fixture.terminal(id)
        val label = "prefilled=$prefilled tools=$tools"
        check(terminal["state"].asString == "FAILED" && terminal["error"].asString.startsWith("Response stopped during reasoning")) { "$label: $terminal" }
        check(terminal["output"].asString.isEmpty()) { "$label: no output from a cut reasoning: ${terminal["output"]}" }
    }
}

/** Regression: a chat run has one output budget, so reasoning that spent all of it left nothing to resume with. The run keeps an answer reserve
 *  (a tenth of the budget, at most 256 tokens) back from every step until a resume has run, and the resume then answers. */
private fun reasoningThatSpendsTheBudgetStillAnswers(tools: List<String>) {
    ConversationFixture().use { fixture ->
        val turn = AtomicInteger()
        fixture.spend = { it.maximumTokens } // the backend uses every token it is given
        fixture.answer = { _, _ ->
            if (turn.getAndIncrement() == 0) { fixture.finishReason = FinishReason.LENGTH; "<think>$CUT" }
            else { fixture.finishReason = FinishReason.STOP; "The product is 42." }
        }
        val id = fixture.conversations.submit(fixture.first, GenerationRequest(listOf(ChatMessage("user", PROMPT)), "fixture",
            GenerationParameters(1000, 0.0, thinkingEffort = "high", approvalMode = "auto_allowed")), tools)["id"] as String
        val terminal = fixture.terminal(id)
        check(terminal["state"].asString == "COMPLETED" && terminal["output"].asString == "The product is 42.") { "tools=$tools: reasoning that spent the budget must still end with an answer: $terminal" }
        check(fixture.turns.map { it.second.maximumTokens } == listOf(900, 100)) { "tools=$tools: the first step leaves a tenth of the budget: ${fixture.turns.map { it.second.maximumTokens }}" }
        check(fixture.turns[1].second.thinkingEffort == "low") { "the resume answers with thinking off" }
    }
    check(ConversationBudget.answerReserve(10_000) == 256 && ConversationBudget.answerReserve(2560) == 256 && ConversationBudget.answerReserve(1000) == 100 && ConversationBudget.answerReserve(639) == 0) { "reserve rule" }
}

private fun cutInsideRule() {
    check(ReasoningText.cutInside("<think>still thinking") == "still thinking") { "an explicit block that never closes is cut" }
    check(ReasoningText.cutInside("still thinking", prefilled = true) == "still thinking") { "a prefilled block that never closes is cut" }
    check(ReasoningText.cutInside("thinking</think>The answer", prefilled = true) == null) { "a closed block is complete" }
    check(ReasoningText.cutInside("<think>done</think>Partial ans") == null) { "an answer cut after the block is an answer" }
    check(ReasoningText.cutInside("A plain cut answer") == null) { "without a block there is no reasoning" }
    check(ReasoningText.cutInside("Use `</think>` in code", prefilled = true) == "Use `</think>` in code") { "a marker inside code does not close the block" }
}

fun main() {
    cutInsideRule()
    for (prefilled in listOf(true, false)) for (tools in listOf(listOf("code.run"), emptyList())) { resumes(prefilled, tools); failsHonestly(prefilled, tools) }
    for (tools in listOf(listOf("code.run"), emptyList())) reasoningThatSpendsTheBudgetStillAnswers(tools)
    println("Conversation cut reasoning checks passed: a cut inside the reasoning resumes with thinking off, never answers with reasoning")
}
