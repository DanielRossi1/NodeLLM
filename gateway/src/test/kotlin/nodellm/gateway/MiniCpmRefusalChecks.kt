package nodellm.gateway

import nodellm.core.*

/** Regression: markup written inside code closes only at a real parameter end; refused calls keep a master-only reason and excerpt. */
fun main() {
    fun call(name: String, vararg params: Pair<String, String>) = "<function name=\"$name\">" +
        params.joinToString("") { "<param name=\"${it.first}\">${it.second}</param>" } + "</function>"
    fun code(output: String): String = MiniCpmToolParser.parse(output).calls.single().arguments.getValue("code")
    val source = "print('</param>')\nprint('</function>')\nprint(a[b[0]]>1 and c < d)"
    check(code(call("code.run", "language" to "python", "code" to source)) == source) { "closing tags inside code are data" }
    check(code("<function name=\"code.run\"><param name=\"language\">python</param><param name=\"code\">print(1 < 2)</param ></function>") == "print(1 < 2)") { "closing tag with a space" }
    check(code(call("code.run", "language" to "python", "code" to "print(a[b[0]]>1)")) == "print(a[b[0]]>1)") { "']]>' in code is escaped in repair" }
    val refused = listOf(
        "<function name=\"code.run\"><param name=\"language\">python</param><param name=\"code\">print(1 < 2)</function>",
        "<function name=\"code.run\"><param name=\"language\">python</param><param name=\"code\">print(1 < 2)</param></function> and more")
    for (bad in refused) {
        val error = runCatching { MiniCpmToolParser.parse(bad) }.exceptionOrNull() as? ToolProtocolError ?: error("refused without ToolProtocolError: $bad")
        check(error.clientMessage.isNotBlank()) { bad }
        check(error.reason.isNotBlank() && error.reason != error.clientMessage || error.reason.startsWith("Text outside")) { "precise reason: ${error.reason}" }
    }
    val lines = mutableListOf<String>()
    ToolCallDiagnostics.sink = { lines += it }
    val raw = "x".repeat(4000) + "<tail>".repeat(10)
    val diagnostic = ToolCallDiagnostics.refused("minicpm-xml", raw, "XML: a reason")
    check(diagnostic.head.length == ToolCallDiagnostics.HEAD_CODE_POINTS && diagnostic.tail == raw.takeLast(512)) { "bounded excerpt" }
    check(diagnostic.length == raw.length && lines.single().contains("reason=XML: a reason")) { "one logcat line with the reason" }
    ToolCallDiagnostics.sink = {}
    val master = ConversationRun(Identity("owner", "c", Role.MASTER, Scopes.user), GenerationRequest(listOf(ChatMessage("user", "Run")), null, GenerationParameters(64)), emptyList(), 4, 5000)
    val user = ConversationRun(Identity("client", "c", Role.USER, Scopes.user), GenerationRequest(listOf(ChatMessage("user", "Run")), null, GenerationParameters(64)), emptyList(), 4, 5000)
    master.recordParseFailure(diagnostic)
    user.recordParseFailure(diagnostic)
    check(master.view()["toolDiagnostics"] != null) { "master sees the record" }
    check(user.view()["toolDiagnostics"] == null && !user.view().toString().contains("xxxx")) { "clients never see raw excerpts" }
    println("MiniCPM refusal checks passed: closing tags and ]]> inside code, precise reasons, bounded master-only diagnostics")
}
