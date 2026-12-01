package nodellm.gateway

import nodellm.core.*
import java.io.File

private val moveTool = ModelTool(ProjectMoveTool.NAME, "Move a file", "path", "Source path", more = listOf("to" to "Target path"))
private val snapshots = "test-fixtures/tool-call-grammar"

/**
 * Snapshot and driver checks of the no-call grammar: a blocked step (SHORT turn with tools, or a closed step) is constrained to text
 * without the protocol's openings; a STANDARD step, or a step with a forced call, keeps its grammar. Run with a directory to rewrite snapshots.
 */
fun main(args: Array<String>) {
    val protocols = mapOf(ToolProtocols.QWEN_XML to "no-call-qwen-xml", ToolProtocols.MINICPM_XML to "no-call-minicpm-xml", ToolProtocols.HERMES_JSON to "no-call-hermes-json")
    for ((protocol, name) in protocols) {
        val body = NoToolCallGrammar.compile(protocol) ?: error("No no-call grammar for $protocol")
        check("\nanswer ::= " in "\n$body" && body.endsWith("\n") && "tc-na-s0 ::=" in body) { "$name shape" }
        if (args.isNotEmpty()) File(args[0], "$name.gbnf").writeText(body)
        else check(File("$snapshots/$name.gbnf").readText() == body) { "$name differs from its snapshot" }
    }
    check(NoToolCallGrammar.compile(null) == null) { "no protocol, nothing to refuse" }
    // The start rule has no empty alternative: a blocked step must answer with at least one character.
    val answerRule = NoToolCallGrammar.compile(ToolProtocols.QWEN_XML).orEmpty().lines().single { it.startsWith("answer ::= ") }
    check("\"\"" !in answerRule) { "the answer must not be empty" }
    shortTurnDriverSetsGrammar()
    closedAndStandardSteps()
    forcedCallKeepsItsGrammar()
    println("No-call grammar checks passed: snapshots per protocol, SHORT and closed steps constrained, STANDARD and forced steps unchanged")
}

private fun shortTurnDriverSetsGrammar() {
    val expected = NoToolCallGrammar.compile(ToolProtocols.QWEN_XML)!!
    ConversationFixture(protocol = ToolProtocols.QWEN_XML).use { fixture ->
        fixture.answer = { _, _ -> "Ciao!" }
        val request = GenerationRequest(listOf(ChatMessage("user", "ok")), "fixture", GenerationParameters(512, 0.0, approvalMode = "auto_allowed"))
        val run = ConversationRun(fixture.first, request, listOf(moveTool), 8, 5000, protocol = ToolProtocols.QWEN_XML)
        ConversationDriver(fixture.jobs, fixture.broker, { change -> change(run) }, { true }).run(run)
        check(run.state == "COMPLETED") { "short run state ${run.state} ${run.error}" }
        check(fixture.turns.isNotEmpty() && fixture.turns.all { it.second.structuredGrammar == expected && it.second.tools.isNotEmpty() }) { "a SHORT run does not set the no-call grammar" }
    }
}

private fun closedAndStandardSteps() {
    val expected = NoToolCallGrammar.compile(ToolProtocols.QWEN_XML)!!
    ConversationFixture(protocol = ToolProtocols.QWEN_XML).use { fixture ->
        val standard = ConversationRun(fixture.first, GenerationRequest(listOf(ChatMessage("user", "Rinomina utils.py in matematica.py")), "fixture",
            GenerationParameters(512, 0.0, approvalMode = "auto_allowed")), listOf(moveTool), 8, 5000, protocol = ToolProtocols.QWEN_XML)
        val work = ConversationParameters.prepare(standard, 512)
        check(work.structuredGrammar.isEmpty() && !work.callsBlocked) { "a STANDARD step must not be constrained" }
        standard.toolsClosed = true
        val closed = ConversationParameters.prepare(standard, 512)
        check(closed.structuredGrammar == expected && closed.callsBlocked && closed.tools.isEmpty()) { "a closed step must refuse calls in text" }
    }
}

private fun forcedCallKeepsItsGrammar() {
    val sent = mutableListOf<String>()
    ToolCallDiagnostics.sink = { sent += it }
    try {
        ConversationFixture(protocol = ToolProtocols.QWEN_XML).use { fixture ->
            val request = GenerationRequest(listOf(ChatMessage("user", "ok")), "fixture", GenerationParameters(512, 0.0, approvalMode = "auto_allowed"))
            val run = ConversationRun(fixture.first, request, listOf(moveTool), 8, 5000, protocol = ToolProtocols.QWEN_XML)
            run.progress.forcedTools = emptySet()
            val forced = ConversationParameters.prepare(run, 512)
            check(forced.structuredGrammar == ToolCallGrammar.compile(ToolProtocols.QWEN_XML, listOf(moveTool))) { "a forced call keeps its grammar" }
            check(sent.any { "grammar skipped" in it }) { "the skipped no-call grammar is logged" }
        }
    } finally {
        ToolCallDiagnostics.sink = {}
    }
}
