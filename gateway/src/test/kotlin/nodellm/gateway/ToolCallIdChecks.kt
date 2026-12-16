package nodellm.gateway

import java.util.UUID
import nodellm.core.ToolProtocols

/** Regression (determinism audit F01): the same model text parsed twice gives the same tool-call ids; ids are unique within a turn and across turns of a run. */
fun main() {
    val minicpm = "<function name=\"code.run\"><param name=\"language\">python</param><param name=\"code\">print(1)</param></function>"
    val qwen = "<tool_call><function=code.run><parameter=language>python</parameter></function></tool_call>"
    val hermes = "<tool_call>{\"name\":\"code.run\",\"arguments\":{\"language\":\"python\"}}</tool_call>"
    val samples = listOf(ToolProtocols.MINICPM_XML to minicpm, ToolProtocols.QWEN_XML to qwen, ToolProtocols.HERMES_JSON to hermes)
    for ((protocol, text) in samples) {
        val first = ToolCallParsers.parse(protocol, text).calls
        val second = ToolCallParsers.parse(protocol, text).calls
        check(first.size == 1 && first == second) { "$protocol: the same text must give the same call and id" }
        check(UUID.fromString(first.single().id).toString() == first.single().id) { "$protocol: id keeps the UUID shape" }
        val sameScope = ToolCallParsers.parse(protocol, text, scope = ToolCallIds.turn("run-a", 1)).calls.single().id
        check(sameScope == ToolCallParsers.parse(protocol, text, scope = ToolCallIds.turn("run-a", 1)).calls.single().id) { "$protocol: same scope, same id" }
        check(sameScope != ToolCallParsers.parse(protocol, text, scope = ToolCallIds.turn("run-a", 2)).calls.single().id) { "$protocol: a later step gets a new id" }
        check(sameScope != ToolCallParsers.parse(protocol, text, scope = ToolCallIds.turn("run-b", 1)).calls.single().id) { "$protocol: another run gets a new id" }
    }
    val twice = "$qwen\n$qwen"
    val calls = ToolCallParsers.parse(ToolProtocols.QWEN_XML, twice, scope = ToolCallIds.turn("run-a", 1)).calls
    check(calls.size == 2 && calls[0].id != calls[1].id) { "identical calls in one turn need distinct ids" }
    val question = "Which format do you want?\n```json\n[\"CSV\",\"JSON\",\"Text\"]\n```"
    check(QuestionPresentation.parse(question) == QuestionPresentation.parse(question)) { "question call is deterministic" }
    check(QuestionPresentation.parse(question, scope = "run-a/1")?.id != QuestionPresentation.parse(question, scope = "run-a/2")?.id) { "question ids are scoped by turn" }
    println("Tool-call id checks passed: same text and scope give the same ids, distinct per call, step and run, UUID-shaped")
}
