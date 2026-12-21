package nodellm.gateway

import nodellm.core.*

/** Tools for every model (17 October): Qwen3.5 calls are parsed strictly; unknown templates get the node's generic protocol. */
fun main() {
    // Qwen3.5 / Bonsai: optional prose, then only complete blocks; multi-line values keep their content exactly.
    val call = "Let me compute it.\n<tool_call>\n<function=python.execute>\n<parameter=code>\nx = 6 * 7\nprint(x)\n</parameter>\n</function>\n</tool_call>"
    val turn = QwenXmlToolParser.parse("plan the work\n</think>\n\n$call", prefilled = true)
    check(turn.reasoning == "plan the work" && turn.calls.single().let { it.name == "python.execute" && it.arguments == mapOf("code" to "x = 6 * 7\nprint(x)") }) { turn.toString() }
    val two = QwenXmlToolParser.parse("<tool_call><function=web.search><parameter=query>python 3.15</parameter></function></tool_call>\n" +
        "<tool_call>\n<function=project.edit_file>\n<parameter=path>\na.py\n</parameter>\n<parameter=old_text>\n- 1)\n</parameter>\n<parameter=new_text>\n)\n</parameter>\n</function>\n</tool_call>")
    check(two.calls.map { it.name } == listOf("web.search", "project.edit_file") && two.calls[1].arguments["old_text"] == "- 1)")
    check(QwenXmlToolParser.parse("Ecco la risposta: 42.").let { it.calls.isEmpty() && it.text == "Ecco la risposta: 42." })
    val literal = call.substringAfter('\n')
    // A complete call runs after prose on the same line, after long prose or inside a fence; an incomplete one is refused.
    for (prefix in listOf("```xml\n", "~~~xml\n", "````xml\n", "Syntax: ", "x".repeat(601)+"\n")) {
        val turn = QwenXmlToolParser.parse(prefix+literal)
        check(turn.calls.single().name == "python.execute") { "Complete call not executed after: $prefix" }
    }
    check(runCatching { QwenXmlToolParser.parse("```xml\n" + literal.substringBefore("</parameter>")) }.exceptionOrNull() is ToolProtocolError) { "incomplete fenced call" }
    val mini = "<function name=\"user.ask\"><param name=\"question\">Example?</param></function>"
    for (prefix in listOf("```xml\n", "~~~xml\n", "````xml\n"))check(MiniCpmToolParser.parse(prefix+mini).calls.single().name == "user.ask")
    for ((bad, reason) in listOf("$call\n<parameter=query>x</parameter>" to "markup after a call", "<tool_call>\n<function=web.search>\n<parameter=query>x" to "truncated",
            "<tool_call><function=Web Search><parameter=q>x</parameter></function></tool_call>" to "invalid name",
            "<tool_call><function=a.b><parameter=q>1</parameter><parameter=q>2</parameter></function></tool_call>" to "duplicate",
            "<tool_call><function=a.b><parameter=q><tool_call><function=c.d></parameter></function></tool_call>" to "nested",
            "<think>never closed <tool_call><function=a.b><parameter=q>x</parameter></function></tool_call>" to "unfinished reasoning"))
        check(runCatching { QwenXmlToolParser.parse(bad) }.exceptionOrNull() is ToolProtocolError) { "refused: $reason" }
    check(ToolCallParsers.parse(ToolProtocols.GENERIC, call).calls.size == 1 && runCatching { ToolCallParsers.parse(null, call) }.isFailure)

    // Protocol per model: verified templates are native, anything else generic, fixed-system models get none.
    check(ToolProtocols.forModel("{{ unknown template }}".toByteArray(), false) == ToolProtocols.GENERIC)
    check(ToolProtocols.forModel("{{ unknown template }}".toByteArray(), true) == null)
    val bonsai = com.google.gson.JsonParser.parseString(java.io.File("native/template-tests/fixtures/bonsai-2-2b.json").readText()).asJsonObject["template"].asString
    check(ToolProtocols.forModel(bonsai.toByteArray(), false) == ToolProtocols.QWEN_XML)

    // Generic protocol: the node lists the tools itself and sends results as ordinary messages.
    val tools = listOf(ModelTool("web.search", "Search the web.", "query", "Search words."),
        ModelTool("project.read_file", "Read a file.", "path", "File path.", listOf("offset" to "Character offset."), optional = setOf("offset")))
    val generic = ToolCallInstructions.apply(GenerationParameters(tools = tools, skillContext = "s".repeat(16_000)), ToolProtocols.GENERIC).skillContext
    check(generic.length <= 16_384 && "- web.search: Search the web." in generic && "offset (optional)" in generic && "<function=TOOL_NAME>" in generic) { "tool list kept whole" }
    check("<function name=" in ToolCallInstructions.apply(GenerationParameters(tools = tools)).skillContext)
    val messages = ToolCallInstructions.genericTurns(listOf(ChatMessage("user", "Cerca"), ChatMessage("assistant", call),
        ChatMessage("tool", "{\"output\":\"A\"}", "1", "web.search"), ChatMessage("tool", "{\"output\":\"B\"}", "2", "web.fetch"), ChatMessage("assistant", "Fatto"))).map { it.message }
    check(messages.map { it.role } == listOf("user", "assistant", "user", "assistant") && "(web.search)" in messages[2].content && "(web.fetch)" in messages[2].content)
    println("Tool protocol checks passed: strict Qwen3.5 calls, generic protocol for unknown templates, none for fixed system prompts, results as messages")
}
