package nodellm.gateway

import nodellm.core.*

private const val CODE_CALL = "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(7)</param></function>"

/** Progress rules of the tool loop. A call after the tools closed is repeated without tools; after the second sterile attempt the run
 *  answers from its results; a batch over the call limit runs its allowed calls; a write of unchanged content is not progress. */
fun main() {
    // Regression (Work, phone): tools closed, then a call. The answer the model writes next is kept and the run completes.
    ConversationFixture().use { fixture ->
        var closed = 0; var call = 0
        fixture.execution = { _, _ -> ToolExecution("404 page not found") }
        fixture.answer = { _, parameters -> if (parameters.tools.isEmpty()) { closed++; if (closed == 1) CODE_CALL else "Answer: the page is missing." }
            else "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(${++call})</param></function>" }
        val run = fixture.terminal(fixture.submit(tokens = 512))
        check(run["state"].asString == "COMPLETED" && "page is missing" in run["output"].asString && fixture.executions.get() == RepeatedResults.CLOSE_AT) { run.toString() }
    }
    // Two sterile final steps do not fail the run: it answers from its results, keeps the text the model wrote, and says why no call ran.
    ConversationFixture().use { fixture ->
        fixture.answer = { _, parameters -> if (parameters.tools.isEmpty()) "Partial answer kept. $CODE_CALL" else CODE_CALL }
        val run = fixture.terminal(fixture.submit(tokens = 512))
        check(run["state"].asString == "COMPLETED" && "Partial answer kept" in run["output"].asString &&
            "kept requesting tools" in run["output"].asString && fixture.executions.get() == 1) { run.toString() }
    }
    // Batch over the limit: the allowed calls run, the rest get a "Not executed" result, and the run still completes.
    ConversationFixture().use { fixture ->
        val three = (1..3).joinToString("") { "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print($it)</param></function>" }
        fixture.execution = { arguments, _ -> ToolExecution("out-${arguments["code"]}") }
        fixture.answer = { messages, _ -> if (messages.last().role == "tool") "All checks ran." else three }
        val request = GenerationRequest(listOf(ChatMessage("user", "Run three checks")), "fixture", GenerationParameters(512, 0.0, approvalMode = "auto_allowed"))
        val id = fixture.conversations.submit(fixture.first, request, listOf("code.run"), calls = 2)["id"] as String
        val run = fixture.terminal(id)
        check(run["state"].asString == "COMPLETED" && fixture.executions.get() == 2) { run.toString() }
        check(fixture.turns.last().first.any { it.role == "tool" && "Not executed" in it.content }) { fixture.turns.last().first.toString() }
    }
    // Unit: identical rewrite is unchanged; a changed write is not; a real edit resets repeat counts; a failed run is no verification.
    val identity = Identity("fixture-master", "native", Role.MASTER, setOf("inference:submit", "jobs:read", "jobs:cancel"))
    fun newRun() = ConversationRun(identity, GenerationRequest(listOf(ChatMessage("user", "edit")), "fixture", GenerationParameters(64, 0.0)), emptyList(), 8, 5000)
    fun write(content: String) = ToolCall("w", ProjectWriteTool.NAME, mapOf("path" to "tests/test_media.py", "content" to content))
    val written = newRun()
    ConversationProgress.record(written, write("print(1)"), failed = false)
    check(ConversationProgress.unchangedWrite(written, write("print(1)"))) { "identical rewrite" }
    check(!ConversationProgress.unchangedWrite(written, write("print(2)"))) { "changed rewrite is a change" }
    check(ConversationProgress.unchangedResult(write("x")).startsWith("File unchanged: tests/test_media.py")) { "unchanged message" }
    val edited = newRun()
    edited.results["same-failure"] = 1
    ConversationProgress.record(edited, ToolCall("e", ProjectEditTool.NAME, mapOf("path" to "a.py")), failed = false)
    check(edited.results.isEmpty()) { "a real edit resets repeat counts" }
    ConversationProgress.record(edited, ToolCall("r", CodeRunTool.NAME, mapOf("code" to "x")), failed = true)
    check(edited.progress.lastRun == 0 && edited.progress.succeeded == 1) { "failed run is no verification" }
    println("Conversation progress checks passed: sterile final steps, batch limit, unchanged writes and progress resets")
}
