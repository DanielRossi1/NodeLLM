package nodellm.gateway

import nodellm.core.*

private val clarification = "I am ready. Please provide the task, question, or details you would like me to work on."
private val offered = listOf(ModelTool(ProjectMoveTool.NAME, "Move a file", "path", "Source path", more = listOf("to" to "Target path")), UserQuestion.schema)

/**
 * Regression: a SHORT "ok" answered in text with no tool call used two generation steps, because the prose question
 * triggered a response-format correction that asks for user.ask, a call the blocked step cannot make. A SHORT turn with a valid text
 * answer finishes in one step; a STANDARD turn keeps its one correction. Each generation also reports its grammar kind and size.
 */
fun main() {
    shortTurnFinishesInOneStep()
    standardTurnKeepsItsCorrection()
    println("Short turn answer checks passed: SHORT clarification finishes in one step, STANDARD keeps its one correction, grammar kind logged")
}

private fun shortTurnFinishesInOneStep() {
    ConversationFixture(protocol = ToolProtocols.QWEN_XML).use { fixture ->
        fixture.answer = { _, _ -> clarification }
        val request = GenerationRequest(listOf(ChatMessage("user", "ok")), "fixture", GenerationParameters(512, 0.0, approvalMode = "auto_allowed"))
        val run = ConversationRun(fixture.first, request, offered, 8, 5000, protocol = ToolProtocols.QWEN_XML)
        ConversationDriver(fixture.jobs, fixture.broker, { change -> change(run) }, { true }).run(run)
        check(run.state == "COMPLETED") { "short run state ${run.state} ${run.error}" }
        check(fixture.turns.size == 1) { "a SHORT turn with a text answer used ${fixture.turns.size} steps" }
        check(run.output.contains("Please provide")) { "the model's own answer is the output" }
        val parameters = fixture.turns.single().second
        check(parameters.structuredGrammarKind == StructuredGrammarKind.NO_CALL) { "the SHORT step carries the no-call grammar" }
        check(StructuredGrammarKind.describe(parameters) == "Grammar attached: kind=no-call bytes=${parameters.structuredGrammar.toByteArray(Charsets.UTF_8).size}") { "grammar line" }
    }
}

private fun standardTurnKeepsItsCorrection() {
    ConversationFixture(protocol = ToolProtocols.QWEN_XML).use { fixture ->
        fixture.answer = { _, _ -> if (fixture.turns.size == 1) clarification else "Fatto." }
        val request = GenerationRequest(listOf(ChatMessage("user", "Spiega la differenza tra liste e tuple in Python.")), "fixture", GenerationParameters(512, 0.0, approvalMode = "auto_allowed"))
        val run = ConversationRun(fixture.first, request, offered, 8, 5000, protocol = ToolProtocols.QWEN_XML)
        ConversationDriver(fixture.jobs, fixture.broker, { change -> change(run) }, { true }).run(run)
        check(run.state == "COMPLETED") { "standard run state ${run.state} ${run.error}" }
        check(fixture.turns.size == 2) { "a STANDARD clarification must keep its one correction (steps=${fixture.turns.size})" }
        check(fixture.turns.all { it.second.structuredGrammarKind == null }) { "a STANDARD step is not constrained" }
    }
}
