package nodellm.gateway

import nodellm.core.ToolProtocols

/** Regression for the Work refusals on MiniCPM: tag spacing, dialect fallback, excerpt logging and format examples. */
fun main() {
    fun code(turn: ModelTurn): String = turn.calls.single().arguments.getValue("code")
    // Tag spacing: a stray space in a structural tag is a tag, and the call keeps both arguments.
    val swallowed = "<function name=\"code.run\"><param name=\"language\">python</param>< param name=\"code\">print(a)</param></function>"
    check(MiniCpmToolParser.parse(swallowed).calls.single().arguments == mapOf("language" to "python", "code" to "print(a)")) { "space after < in a tag" }
    val closing = "<function name=\"code.run\"><param name=\"language\">python</param><param name=\"code\">print(a)</ param></function>"
    check(MiniCpmToolParser.parse(closing).calls.single().arguments.getValue("code") == "print(a)") { "</ param> closes the value" }
    val spaced = "< function name=\"code.run\" ><param name=\"language\">python</param ><param name=\"code\">x = 1</param></ function >"
    check(MiniCpmToolParser.parse(spaced).calls.single().name == "code.run") { "spaces in function tags" }
    check(code(MiniCpmToolParser.parse("<function name=\"code.run\"><param name=\"language\">python</param><param name=\"code\">if a < param: pass</param></function>")) == "if a < param: pass") { "code text stays text" }
    // Dialect fallback: the label names the dialect that actually parsed the call.
    val qwen = MiniCpmDialects.parse("<function=code.run>\n<parameter=language>\npython\n</parameter>\n<parameter=code>\nprint(1 < 2)\n</parameter>\n</function>")
    check(qwen.protocol == ToolProtocols.QWEN_XML && qwen.calls.single().name == "code.run" && code(qwen) == "print(1 < 2)") { "bare Qwen call" }
    val wrapped = MiniCpmDialects.parse("<tool_call>\n<function=code.run>\n<parameter=language>\npython\n</parameter>\n<parameter=code>\nprint(1)\n</parameter>\n</function>\n</tool_call>")
    check(wrapped.protocol == ToolProtocols.QWEN_XML && code(wrapped) == "print(1)") { "wrapped Qwen call" }
    val hermes = MiniCpmDialects.parse("<tool_call>{\"name\": \"code.run\", \"arguments\": {\"language\": \"python\", \"code\": \"print(2)\"}}</tool_call>")
    check(hermes.protocol == ToolProtocols.HERMES_JSON && code(hermes) == "print(2)") { "Hermes JSON call" }
    val minicpm = MiniCpmDialects.parse(swallowed)
    check(minicpm.protocol == ToolProtocols.MINICPM_XML && minicpm.calls.size == 1) { "primary dialect keeps its label" }
    val prose = MiniCpmDialects.parse("Ciao, nessuno strumento.")
    check(prose.calls.isEmpty() && prose.text == "Ciao, nessuno strumento." && prose.protocol == ToolProtocols.MINICPM_XML) { "plain answer" }
    val refused = "<function name=\"code.run\"><param name=\"language\">python</param><param name=\"code\">print(1 < 2)</function>"
    check(runCatching { MiniCpmDialects.parse(refused) }.exceptionOrNull() is ToolProtocolError) { "unclosed call stays refused" }
    val brokenHermes = "<tool_call>{\"name\": \"code.run\", \"arguments\": {\"code\": \"x\""
    check(runCatching { MiniCpmDialects.parse(brokenHermes).calls }.getOrDefault(emptyList()).isEmpty()) { "broken Hermes never executes" }
    // Excerpt: 400 head and 200 tail characters, control characters escaped, one line.
    val raw = "A".repeat(500) + "B".repeat(300) + "\n\t" + "C".repeat(150)
    val excerpt = ToolCallDiagnostics.excerpt(raw)
    check(excerpt == "A".repeat(400) + " ... " + "B".repeat(48) + "\\u000a\\u0009" + "C".repeat(150)) { "bounded head and tail, controls escaped: $excerpt" }
    val lines = mutableListOf<String>()
    ToolCallDiagnostics.excerptSink = { lines += it }
    ToolCallDiagnostics.refused("minicpm-xml", raw, "XML: stray")
    ToolCallDiagnostics.excerptSink = {}
    check(lines.single().startsWith("Tool call excerpt: protocol=minicpm-xml length=${raw.length} text=\"")) { "excerpt line for logcat" }
    // Self-correction: the refusal carries a format example that the same protocol parses back to the same code.
    val tools = listOf(CodeRunTool.schema(false))
    for (protocol in listOf(ToolProtocols.MINICPM_XML, ToolProtocols.QWEN_XML, ToolProtocols.HERMES_JSON)) {
        val example = ToolCallInstructions.correctionExample(protocol, CodeRunTool.NAME, tools) ?: error("example for $protocol")
        val text = example.substringAfter(": ")
        check(ToolCallParsers.parse(protocol, text).calls.single().arguments.getValue("code") == "print(1 < 2)") { "example parses for $protocol" }
        val output = ModelJson.parse(ArgumentCorrection.malformed("bad", true, example)).asJsonObject.get("output").asString
        check(output.contains(text)) { "malformed carries example" }
    }
    check(ToolCallInstructions.correctionExample(ToolProtocols.MINICPM_XML, "documents.read", tools) == null) { "no example for other tools" }
    // Required arguments: a chat code run without code is refused with the missing field named.
    val chat = CodeRunTool.schema(false)
    check(!chat.accepts(mapOf("language" to "python")) && chat.accepts(mapOf("language" to "python", "code" to "print(1)"))) { "code and language required" }
    check(ArgumentCorrection.message(chat, nodellm.core.ToolCall("id", CodeRunTool.NAME, mapOf("language" to "python"))).contains("Missing required string fields: code")) { "missing field reason" }
    println("Tool dialect checks passed: tag spacing, dialect labels, bounded excerpts, format examples, required arguments")
}
