package nodellm.gateway

import nodellm.core.*

private const val CALL = "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(7)</param></function>"

/** Final answers without tool calls: a success claim is checked once, a cut inside the reasoning resumes with thinking off at most
 *  twice, and truncated tool output keeps its end. Claim-versus-evidence rules are in ConversationClaimChecks. */
fun main() {
    // Claim without any run: one correction, then the answer is kept and marked as not verified.
    ConversationFixture().use { fixture ->
        fixture.answer = { _, _ -> "Tests passed successfully." }
        val run = fixture.terminal(fixture.submit(tokens = 256))
        check(run["state"].asString == "COMPLETED" && fixture.turns.size == 2 && fixture.executions.get() == 0) { run.toString() }
        check("no test was run after the last change" in fixture.turns.last().first.last().content) { fixture.turns.last().first.toString() }
        check("Not verified" in run["output"].asString && "Tests passed" in run["output"].asString) { run.toString() }
    }
    // Claim after a successful run: nothing is corrected.
    ConversationFixture().use { fixture ->
        fixture.answer = { messages, _ -> if (messages.last().role == "tool") "Tests passed successfully." else CALL }
        val run = fixture.terminal(fixture.submit(tokens = 256))
        check(run["state"].asString == "COMPLETED" && fixture.turns.size == 2 && fixture.executions.get() == 1 && "Not verified" !in run["output"].asString) { run.toString() }
    }
    // Cut inside the reasoning: resumes with thinking off, the model answers on the second step.
    ConversationFixture().use { fixture ->
        fixture.finishReason = FinishReason.LENGTH
        fixture.answer = { _, parameters -> if (parameters.thinkingEffort == "low") { fixture.finishReason = FinishReason.STOP; "The answer is 42." }
            else "" }
        val result = fixture.terminal(fixture.submit(tokens = 512))
        check(result["state"].asString == "COMPLETED" && "42" in result["output"].asString && fixture.turns.size == 2) { result.toString() }
        check("Thinking is off" in fixture.turns.last().first.last().content && fixture.turns.last().second.thinkingEffort == "low") { result.toString() }
    }
    // Two resumes that still end inside the reasoning fail the run.
    ConversationFixture().use { fixture ->
        fixture.finishReason = FinishReason.LENGTH
        fixture.answer = { _, _ -> "" }
        val result = fixture.terminal(fixture.submit(tokens = 512))
        check(result["state"].asString == "FAILED" && fixture.turns.size == 3 && "stopped during reasoning" in result["error"].asString) { result.toString() }
    }
    val long = "HEAD-" + "x".repeat(10_000) + "-TAIL"
    val cut = ToolText.headAndTail(long)
    check(cut.length <= ToolText.MODEL_CHARACTERS && cut.startsWith("HEAD-") && cut.endsWith("-TAIL")) { "tail kept" }
    check(ToolText.headAndTail("short") == "short") { "short text unchanged" }
    println("Conversation final checks passed: success claims, reasoning resume and head-and-tail output")
}
