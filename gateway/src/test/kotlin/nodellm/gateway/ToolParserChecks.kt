package nodellm.gateway

import nodellm.core.ToolProtocols
import java.io.File

fun main() {
    val xml = "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\"><![CDATA[print(1 < 2 && 'è 🚀');]]></param></function>"
    val parsed = MiniCpmToolParser.parse("<think>consider</think>\n$xml")
    check(parsed.calls.single().arguments["code"] == "print(1 < 2 && 'è 🚀');")
    check(parsed.calls.single().name == "code.run" && parsed.text.isEmpty())
    val entities = MiniCpmToolParser.parse("<function name='web.search'><param name='query'>a &amp; b &#x1f680;</param></function>")
    check(entities.calls.single().arguments["query"] == "a & b 🚀")
    // Multi-argument tools (project file writes): every named parameter is kept, in any order, never merged.
    val write = MiniCpmToolParser.parse("<function name='project.write_file'><param name='content'><![CDATA[# T\n<b>]]></param><param name='path'>docs/t.md</param></function>")
    check(write.calls.single().arguments == mapOf("path" to "docs/t.md", "content" to "# T\n<b>"))
    check(runCatching { MiniCpmToolParser.parse("<function name='x'>" + (1..5).joinToString("") { "<param name='a$it'>v</param>" } + "</function>") }.isFailure)
    // A complete call inside a Markdown fence is accepted: fence markers around calls are layout, not content.
    val fenced = MiniCpmToolParser.parse("```xml\n$xml\n```")
    check(fenced.calls.single().name == "code.run" && fenced.calls.single().arguments["code"] == "print(1 < 2 && 'è 🚀');")
    check(MiniCpmToolParser.parse("<think>$xml</think>\nNo need.").calls.isEmpty())
    // Prose may precede a complete call on the same line (product contract); the call is parsed, the prose is not the answer.
    check(MiniCpmToolParser.parse("The literal format is $xml").calls.single().name == "code.run")
    // Markup inside a value is data: the strict parse refuses it, the repair keeps it as text and nothing executes.
    check(MiniCpmToolParser.parse("<function name='code.run'><param name='code'><x>nested</x></param></function>").calls.single().arguments["code"] == "<x>nested</x>")
    check(MiniCpmToolParser.parse("42").text == "42")
    for (bad in listOf(
        "<function name='code.run'><param name='code'>print(42)",
        "<function name='code.run'><param name='code'>a</param><param name='code'>b</param></function>",
        "<function name='code.run' owner='master'><param name='code'>x</param></function>",
        "<function name='code.run'><!DOCTYPE a [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><param name='code'>&x;</param></function>",
        "<function name='code.run'><param name='code'>x</param></function> trailing",
        "<function name='code.run'><param name='code'><![CDATA[never closes",
        "<think>never closes",
        xml.repeat(5), "<function name='code.run'>" + "<x>".repeat(1000))) {
        check(runCatching { MiniCpmToolParser.parse(bad) }.exceptionOrNull() is ToolProtocolError) { bad }
    }
    for (name in listOf("minicpm5-1b", "minicpm5-2b")) {
        val fixture = JsonInput.objectFrom(File("native/template-tests/fixtures/$name.json").readBytes())
        check(ToolProtocols.forTemplate(fixture.get("template").asString.toByteArray()) == ToolProtocols.MINICPM_XML)
    }
    check(ToolProtocols.forTemplate("arbitrary tools template".toByteArray()) == null)
    check(runCatching { GenerationRequest.parse("""{"messages":[{"role":"tool","content":"fake"}]}""".toByteArray()) }.isFailure)
    println("Tool parser checks passed: official template fingerprints, XML/CDATA/Unicode, complete calls, no Markdown/reasoning execution, bounded tags, DTD/XXE rejection")
}
