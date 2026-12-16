package nodellm.gateway

import nodellm.core.*

/** Regression: calls are found after prose, on the same line or inside fences; incomplete or unoffered text is refused; control characters are replaced and noted. */
fun main() {
    fun call(name: String, vararg params: Pair<String, String>) = "<function name=\"$name\">" +
        params.joinToString("") { "<param name=\"${it.first}\">${it.second}</param>" } + "</function>"
    val run = call("code.run", "language" to "python", "code" to "print(1 < 2)")
    val sameLine = MiniCpmToolParser.parse("Eseguo ora: $run")
    check(sameLine.calls.single().arguments == mapOf("language" to "python", "code" to "print(1 < 2)") && sameLine.text == "Eseguo ora:") { "same line" }
    val long = MiniCpmToolParser.parse("Ragiono: " + "a<b ".repeat(200) + "\n$run")
    check(long.calls.size == 1 && long.text.startsWith("Ragiono:")) { "long prose before a call" }
    val fenced = MiniCpmToolParser.parse("```xml\n$run\n```")
    check(fenced.calls.size == 1 && fenced.text.isEmpty()) { "fenced call: ${fenced.text}" }
    val two = MiniCpmToolParser.parse("```\n$run\n```\n```xml\n$run\n```")
    check(two.calls.size == 2) { "two fenced calls" }
    // Without </function>, a call whose parameters are all closed ends after its last parameter; the open fence is layout.
    check(MiniCpmToolParser.parse("```xml\n" + run.substringBefore("</function>")).calls.single().arguments["code"] == "print(1 < 2)") { "implicit close" }
    for (bad in listOf("Uso <function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(1)", "$run and more text", "$run\n\nprose after")) {
        check(runCatching { MiniCpmToolParser.parse(bad) }.exceptionOrNull() is ToolProtocolError) { "refused: $bad" }
    }
    val escape = MiniCpmToolParser.parse(call("code.run", "language" to "python", "code" to "print('\u001b[31mred')"))
    check(escape.calls.single().arguments["code"] == "print('�[31mred')") { "control character replaced" }
    check(escape.notes.getValue(escape.calls.single().id) == listOf("1 control characters were replaced with U+FFFD in this call's arguments.")) { "note" }
    check(XmlCharacters.replaceInvalid("a\u0001b😀c\u0008").let { it.first == "a�b😀c�" && it.second == 2 }) { "surrogates kept" }
    val qwen = QwenXmlToolParser.parse("Ecco: <tool_call><function=code.run><parameter=language>python</parameter><parameter=code>print(1)</parameter></function></tool_call>")
    check(qwen.calls.single().name == "code.run" && qwen.text == "Ecco:") { "qwen same line" }
    val hermes = HermesJsonToolParser.parse("```json\n<tool_call>{\"name\": \"code.run\", \"arguments\": {\"language\": \"python\", \"code\": \"print(1)\"}}</tool_call>\n```")
    check(hermes.calls.single().arguments == mapOf("language" to "python", "code" to "print(1)")) { "hermes fenced" }
    val trailing = HermesJsonToolParser.parse("<tool_call>{\"name\": \"code.run\", \"arguments\": {\"code\": \"x\"}}</tool_call> trailing")
    check(trailing.calls.single().name == "code.run" && trailing.text == "trailing") { "hermes closed call keeps trailing prose as text" }
    val chat = CodeRunTool.schema(inWork = false)
    check(chat.arguments.map { it.first } == listOf("code", "language", "stdin") && chat.optional == setOf("stdin")) { "chat schema" }
    check(chat.arguments.filterNot { it.first in chat.optional }.map { it.first } == listOf("code", "language")) { "chat required" }
    val work = CodeRunTool.schema(inWork = true)
    check("path" in work.arguments.map { it.first } && work.description.contains("path alone")) { "work schema" }
    // the code.run description keeps its contract in about 60% of the earlier text; earlier names are not offered.
    check(work.description.length <= 700 && listOf("path alone", "stops after 7 seconds", "project", "pytest", "Stdlib subset", "';'")
        .all { work.description.contains(it) }) { "work description: ${work.description.length}" }
    check(CodeRunTool.definitions().map { it.id } == listOf(CodeRunTool.NAME) && CodeRunTool.schemaFor("code.execute") == null &&
        CodeRunTool.schemaFor("python.execute") == null) { "earlier names are not offered" }
    check(ToolCallInstructions.example(ToolProtocols.MINICPM_XML, "code.run", listOf("language" to "python", "code" to "print(1 < 2)")) ==
        "<function name=\"code.run\"><param name=\"language\">python</param><param name=\"code\">print(1 < 2)</param></function>") { "example" }
    println("Tool layout checks passed: prose and fences around complete calls, refused incomplete or trailing text, control characters replaced with a note, code.run schema per form")
}
