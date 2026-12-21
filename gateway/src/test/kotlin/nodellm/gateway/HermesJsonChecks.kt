package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*
import java.io.File

/** Hermes JSON calls (Qwen3 fixture, Granite-style arrays): strict parsing, refusals, instruction round-trip and the run path. */
fun main() {
    val qwen = JsonParser.parseString(File("native/template-tests/fixtures/qwen3-0.6b.json").readText()).asJsonObject["template"].asString.toByteArray()
    check(ToolProtocols.forModel(qwen, false) == ToolProtocols.HERMES_JSON) { "qwen3-0.6b fixture uses the Hermes protocol" }
    // SmolLM3 has no tojson: its tools are rendered with `| string` and the call instruction is an escaped Jinja string.
    val smol = JsonParser.parseString(File("native/template-tests/fixtures/smollm3-3b.json").readText()).asJsonObject["template"].asString.toByteArray()
    check(ToolProtocols.forModel(smol, false) == ToolProtocols.HERMES_JSON) { "smollm3-3b fixture uses the Hermes protocol" }
    fun call(name: String, arguments: String) = "<tool_call>\n{\"name\": \"$name\", \"arguments\": $arguments}\n</tool_call>"
    fun quoted(text: String) = ModelJson.write(text)
    fun parse(text: String, prefilled: Boolean = false) = HermesJsonToolParser.parse(text, prefilled)
    fun refused(text: String) = runCatching { parse(text) }.exceptionOrNull() is ToolProtocolError

    // Qwen3 format: prose, then one call; the argument keeps quotes, newlines and '<' exactly.
    val code = "print(\"a<b\")\nx = 'q' && y"
    val single = parse("Let me compute.\n" + call("python.execute", "{\"code\": ${quoted(code)}}")).calls.single()
    check(single.name == "python.execute" && single.arguments == mapOf("code" to code)) { single.toString() }
    // Regression: a 2B model wrote mcp.call's fields beside the name; they are read as its arguments, only for mcp.call.
    val flat = parse("<tool_call>\n{\"name\": \"mcp.call\", \"server\": \"builtin\", \"tool\": \"location_last_known\"}\n</tool_call>").calls.single()
    check(flat.name == "mcp.call" && flat.arguments == mapOf("server" to "builtin", "tool" to "location_last_known")) { flat.toString() }
    check(McpCallTool.completed(flat).arguments == flat.arguments + ("arguments" to "{}")) { "a call without arguments gets an empty object" }
    check(McpCallTool.completed(ToolCall("1", "web.search", mapOf("query" to "a"))).arguments == mapOf("query" to "a")) { "other tools are untouched" }
    check(refused("<tool_call>\n{\"name\": \"web.search\", \"server\": \"builtin\"}\n</tool_call>")) { "extra fields stay refused for other tools" }
    // Regression: a repeated member name kept the last value silently, unlike the Qwen XML parser, which refuses a duplicate parameter.
    check(refused("<tool_call>\n{\"name\": \"web.search\", \"arguments\": {\"query\": \"a\", \"query\": \"b\"}}\n</tool_call>")) { "duplicate argument names are refused" }
    check(refused("<tool_call>\n{\"name\": \"web.search\", \"name\": \"python.execute\", \"arguments\": {\"query\": \"a\"}}\n</tool_call>")) { "a duplicate call name is refused" }
    // Regression: {"name":"network_status","arguments":{}} (a tool without arguments called by its own name) reaches the unknown-tool correction.
    val bare = parse(call("network_status", "{}")).calls.single()
    check(bare.name == "network_status" && bare.arguments.isEmpty()) { bare.toString() }
    check(ArgumentCorrection.unknown(bare, listOf("mcp.tools", "mcp.call")).contains("\"tool\":\"network_status\"")) { "the correction shows the mcp.call form" }
    check(!ArgumentCorrection.unknown(bare, listOf("web.search")).contains("builtin")) { "no mcp.call hint without mcp.call" }
    // Several calls in one turn keep their order and are all parsed.
    val two = parse(call("web.search", "{\"query\": \"a\"}") + "\n" + call("web.fetch", "{\"url\": \"https://example.org\"}"))
    check(two.calls.map { it.name } == listOf("web.search", "web.fetch")) { two.calls.toString() }
    // Granite-style: one block holding an array of call objects.
    val array = parse("<tool_call>\n[{\"name\": \"web.search\", \"arguments\": {\"query\": \"b\"}}, {\"name\": \"web.fetch\", \"arguments\": {\"url\": \"u\"}}]\n</tool_call>")
    check(array.calls.map { it.name } == listOf("web.search", "web.fetch")) { array.calls.toString() }
    // Numbers and booleans are kept as their literal text, since every schema argument is text.
    check(parse(call("web.search", "{\"query\": \"c\", \"limit\": 5, \"exact\": true}")).calls.single().arguments == mapOf("query" to "c", "limit" to "5", "exact" to "true"))
    // Reasoning is split off; a plain answer is text, and a complete call inside a fence is parsed like any other call.
    val reasoned = parse("plan the call\n</think>\n\n" + call("web.search", "{\"query\": \"d\"}"), prefilled = true)
    check(reasoned.reasoning == "plan the call" && reasoned.calls.size == 1)
    check(parse("Ecco la risposta: 42.").let { it.calls.isEmpty() && it.text == "Ecco la risposta: 42." })
    check(parse("```\n" + call("web.search", "{\"query\": \"e\"}") + "\n```").calls.single().arguments["query"] == "e") { "fenced call parsed" }

    // Malformed, truncated or unsafe blocks are refused with a protocol error, so the correction path applies.
    val refusals = mapOf(
        "truncated" to "<tool_call>\n{\"name\": \"web.search\", \"arguments\": {\"query\": \"x",
        "single quotes" to "<tool_call>{'name': 'web.search', 'arguments': {'query': 'x'}}</tool_call>",
        "trailing comma" to "<tool_call>{\"name\": \"web.search\", \"arguments\": {\"query\": \"x\",}}</tool_call>",
        "raw newline in string" to "<tool_call>{\"name\": \"web.search\", \"arguments\": {\"query\": \"x\ny\"}}</tool_call>",
        "arguments as text" to "<tool_call>{\"name\": \"web.search\", \"arguments\": \"{\\\"query\\\": \\\"x\\\"}\"}</tool_call>",
        "nested argument" to call("web.search", "{\"query\": {\"text\": \"x\"}}"),
        "null argument" to call("web.search", "{\"query\": null}"),
        "extra key" to "<tool_call>{\"name\": \"web.search\", \"arguments\": {\"query\": \"x\"}, \"id\": \"1\"}</tool_call>",
        "invalid name" to call("Web Search", "{\"query\": \"x\"}"),
        "five arguments" to call("web.search", "{\"a\": \"1\", \"b\": \"2\", \"c\": \"3\", \"d\": \"4\", \"e\": \"5\"}"),
        "prose inside the tag" to "<tool_call>{\"name\": \"web.search\", \"arguments\": {\"query\": \"x\"}} done</tool_call>",
        "top-level scalar" to "<tool_call>\"web.search\"</tool_call>",
        "oversized block" to "<tool_call>{\"name\": \"web.search\", \"arguments\": {\"query\": \"" + "x".repeat(17_000) + "\"}}</tool_call>",
        "five calls" to (1..5).joinToString("\n") { call("web.search", "{\"query\": \"$it\"}") },
    )
    for ((reason, text) in refusals) check(refused(text)) { "accepted: $reason" }
    // Prose after an explicitly closed call is visible text; the call runs (BUG-042 parser round).
    val afterCall = parse(call("web.search", "{\"query\": \"x\"}") + "\nI ran it.")
    check(afterCall.calls.single().name == "web.search" && afterCall.text == "I ran it.") { "text after a closed call" }

    // The example shown to the model parses back to the same call, whatever the value contains.
    val value = "a \"quoted\" <x> & 'y'\nline"
    val example = ToolCallInstructions.example(ToolProtocols.HERMES_JSON, "web.search", "query", value)
    check(parse(example).calls.single().arguments == mapOf("query" to value)) { example }

    // Through the run: a valid call executes and its result returns in the template's tool role; unknown tools never run.
    ConversationFixture(protocol = ToolProtocols.HERMES_JSON).use { fixture ->
        fixture.answer = { messages, _ -> if (messages.last().role == "tool") "42" else call("code.run", "{\"language\": \"javascript\", \"code\": \"print(6 * 7)\"}") }
        val done = fixture.terminal(fixture.submit())
        check(done.get("state").asString == "COMPLETED" && fixture.executions.get() == 1) { done.toString() }
        check(fixture.turns[1].first.last().role == "tool") { "tool result is sent with the tool role" }
    }
    ConversationFixture(protocol = ToolProtocols.HERMES_JSON).use { fixture ->
        fixture.answer = { _, _ -> call("nope.tool", "{\"code\": \"x\"}") }
        check(fixture.terminal(fixture.submit()).get("state").asString == "FAILED" && fixture.executions.get() == 0)
    }
    // Output cut inside the call: nothing runs and the run ends with the output-limit reason.
    ConversationFixture(protocol = ToolProtocols.HERMES_JSON).use { fixture ->
        fixture.finishReason = FinishReason.LENGTH
        fixture.answer = { _, _ -> "<tool_call>\n{\"name\": \"code.run\", \"arguments\": {\"code\": \"print(" }
        val cut = fixture.terminal(fixture.submit(tokens = 64))
        check(cut.get("state").asString == "FAILED" && fixture.executions.get() == 0 && "output limit" in cut.get("error").asString) { cut.toString() }
    }
    println("Hermes JSON checks passed: Qwen3 and Granite-style calls, strict refusals, instruction round-trip, tool results in the tool role, unknown and truncated calls never run")
}
