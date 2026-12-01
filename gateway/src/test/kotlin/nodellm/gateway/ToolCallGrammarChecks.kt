package nodellm.gateway

import nodellm.core.*
import java.io.File

private val moveTool = ModelTool(ProjectMoveTool.NAME, "Move a file", "path", "Source path", more = listOf("to" to "Target path"))
private val writeTool = ModelTool(ProjectWriteTool.NAME, "Write a file", "path", "File path", more = listOf("content" to "Text"),
    optional = setOf("content"))
private val offered = listOf(moveTool, writeTool)
private val snapshots = "test-fixtures/tool-call-grammar"

/** Snapshot of each protocol's grammar, the optional argument and the driver's correction step. Run with a directory to rewrite snapshots. */
fun main(args: Array<String>) {
    val protocols = mapOf(ToolProtocols.QWEN_XML to "qwen-xml", ToolProtocols.MINICPM_XML to "minicpm-xml", ToolProtocols.HERMES_JSON to "hermes-json")
    for ((protocol, name) in protocols) {
        val grammar = ToolCallGrammar.compile(protocol, offered) ?: error("No grammar for $protocol")
        check(grammar.startsWith("answer ::= ") && grammar.endsWith("\n")) { "$name shape" }
        if (args.isNotEmpty()) File(args[0], "$name.gbnf").writeText(grammar)
        else check(File("$snapshots/$name.gbnf").readText() == grammar) { "$name differs from its snapshot" }
    }
    val qwen = ToolCallGrammar.compile(ToolProtocols.QWEN_XML, offered)!!
    check("\"<function=${ProjectMoveTool.NAME}>\\n\"" in qwen && "\"<parameter=to>\\n\"" in qwen) { "qwen names and required argument" }
    check("\"</function>\\n\"" in qwen && "\"</tool_call>\"" in qwen) { "qwen closing" }
    check(ToolCallGrammar.compile(ToolProtocols.GENERIC, offered) == qwen) { "generic uses the Qwen layout" }
    check(ToolCallGrammar.compile(ToolProtocols.QWEN_XML, emptyList()) == null) { "no tools, no grammar" }
    check(ToolCallGrammar.compile("unknown-protocol", offered) == null) { "unknown protocol is not forced" }
    check(ToolCallGrammar.compile(ToolProtocols.HERMES_JSON, listOf(moveTool)).orEmpty().contains("tc-json-string")) { "hermes strings" }
    driverCorrectionCarriesGrammar()
    println("Tool call grammar checks passed: snapshots per protocol, required and optional arguments, correction step keeps thinking under a reasoning cap")
}

/** A move announced and not performed: the correction step is grammar-constrained, the first step is not. */
private fun driverCorrectionCarriesGrammar() {
    ConversationFixture(protocol = ToolProtocols.QWEN_XML).use { fixture ->
        fixture.answer = { messages, _ -> if (messages.last().role == "user" && messages.size == 1) "Let me move it now." else "Done." }
        val request = GenerationRequest(listOf(ChatMessage("user", "Rinomina utils.py in matematica.py")), "fixture",
            GenerationParameters(512, 0.0, approvalMode = "auto_allowed"))
        val run = ConversationRun(fixture.first, request, listOf(moveTool), 8, 5000, protocol = ToolProtocols.QWEN_XML)
        ConversationDriver(fixture.jobs, fixture.broker, { change -> change(run) }, { true }).run(run)
        check(run.state == "COMPLETED" && fixture.turns.size == 2) { "state ${run.state} turns ${fixture.turns.size} ${run.error}" }
        val first = fixture.turns[0].second
        val correction = fixture.turns[1].second
        check(first.structuredGrammar.isEmpty() && first.thinkingEffort == "auto") { "first step must stay unconstrained" }
        check(correction.structuredGrammar == ToolCallGrammar.compile(ToolProtocols.QWEN_XML, listOf(moveTool))) { "correction grammar" }
        check(correction.thinkingEffort == first.thinkingEffort && correction.reasoningStage == ReasoningStage.FORCED_CALL) { "correction step keeps thinking with a capped stage" }
        check(run.progress.forcedTools == null) { "forced step cleared after the step" }
    }
}
