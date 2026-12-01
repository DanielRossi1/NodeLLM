package nodellm.gateway

import nodellm.core.*

private const val RUN_CALL = "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(1)</param></function>"

/**
 * a SHORT Work turn ("ok") whose model still writes a call. The call is refused and must not run; the run ends
 * after that step with the model's visible text, with no further step and no final-gate correction.
 */
fun main() {
    refusedCallEndsRun("Eseguo il codice ora.\n$RUN_CALL", expectedAnswer = "Eseguo il codice ora.")
    // Only a refused call: the answer says that nothing ran and what to do, never a bare "finished without an answer".
    refusedCallEndsRun(RUN_CALL, expectedAnswer = "The model asked for a tool, but nothing was run", exact = false)
    check(ConversationNoAnswer.refused(emptyList()) == "The model asked for a tool, but nothing was run. Send your request again, or ask for the answer without tools.")
    check(ConversationNoAnswer.refused(listOf("Tools are closed")).contains("(Tools are closed)") && !ConversationNoAnswer.EMPTY.contains("finished without"))
    // The phone's case: earlier work was requested, and the refused reply claims it was done; the final gate must not continue the run.
    refusedCallEndsRun("Ho rinominato utils.py in matematica.py e i test sono passati.\n$RUN_CALL",
        expectedAnswer = "Ho rinominato utils.py in matematica.py e i test sono passati.", earlier = true)
    println("Short turn run checks passed: a refused call ends a SHORT run after its step, the visible text is the answer and nothing runs")
}

private fun refusedCallEndsRun(reply: String, expectedAnswer: String, earlier: Boolean = false, exact: Boolean = true) {
    val tools = listOf(CodeRunTool.schema())
    var executed = 0
    ConversationFixture().use { fixture ->
        fixture.answer = { _, _ -> reply }
        val history = if (earlier) listOf(ChatMessage("user", "Rinomina utils.py in matematica.py ed esegui i test."), ChatMessage("assistant", "Ok, lo faccio."), ChatMessage("user", "ok"))
            else listOf(ChatMessage("user", "ok"))
        val request = GenerationRequest(history, "fixture",
            GenerationParameters(512, 0.0, tools = tools, approvalMode = "auto_allowed"))
        val run = ConversationRun(fixture.first, request, tools, 10, 5000, project = "fixture-project")
        check(run.turnWeight == TurnWeight.SHORT) { "the greeting is a SHORT turn: ${run.turnWeight}" }
        val broker = ToolBroker(ToolPolicy(mapOf(CodeRunTool.NAME to Decision.ALLOW)), object : ToolExecutor {
            override fun definitions() = listOf(ToolDefinition(CodeRunTool.NAME, CodeRunTool.NAME, true, "Fixture"))
            override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
                executed++
                return ToolExecution("1")
            }
        }, fixture.keys::active)
        ConversationDriver(fixture.jobs, broker, { change -> change(run) }, { true }).run(run)
        check(fixture.turns.size == 1) { "the run ends after the refused step, not ${fixture.turns.size} steps: ${run.error}" }
        check(run.state == "COMPLETED") { "state ${run.state}: ${run.error}" }
        check(executed == 0 && run.progress.done.isEmpty()) { "the refused call ran" }
        check(run.transcript.none { it.role == "tool" }) { "the refusal is not fed back to the model" }
        check(if (exact) run.output == expectedAnswer else run.output.startsWith(expectedAnswer)) { "answer '${run.output}' expected '$expectedAnswer'" }
    }
}
