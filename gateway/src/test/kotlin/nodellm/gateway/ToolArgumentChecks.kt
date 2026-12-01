package nodellm.gateway

import nodellm.core.*

/**
 * phone run (Work, Qwen3.5-2B): a call with no arguments to an unregistered name, a code run with both code and path,
 * and "./" paths. Each now gets a reason the model can act on; the debug log names fields and reasons, never values.
 */
fun main() {
    // A zero-argument call is a complete call: an unknown name reaches the tool-name check instead of the markup refusal.
    val listFiles = QwenXmlToolParser.parse("<tool_call>\n<function=project.list_files>\n</function>\n</tool_call>")
    check(listFiles.calls.map { it.name } == listOf("project.list_files") && listFiles.calls.single().arguments.isEmpty() && listFiles.refusals.isEmpty()) { listFiles.toString() }
    val unknown = ArgumentCorrection.unknown(listFiles.calls.single(), listOf("project.read_file", "code.run"))
    check("project.list_files is not available here" in unknown && "project.read_file, code.run" in unknown) { unknown }
    // A truncated call with an open parameter is still refused, never run.
    val truncated = runCatching { QwenXmlToolParser.parse("<tool_call>\n<function=code.run>\n<parameter=code>\nprint(1)") }
    check(truncated.isFailure || truncated.getOrThrow().calls.isEmpty()) { "truncated value ran" }

    // Code run with both forms: the refusal says what to keep; the path-only form still names the project file.
    val both = runCatching { CodeRunTool.validate(CodeRunTool.NAME, mapOf("project" to "p", "path" to "main.py", "code" to "print(1)", "language" to "python")) }
    check("not both" in (both.exceptionOrNull()?.message ?: "")) { "both forms: ${both.exceptionOrNull()?.message}" }
    val neither = runCatching { CodeRunTool.validate(CodeRunTool.NAME, mapOf("language" to "python")) }
    check("pass code with language, or path alone" in (neither.exceptionOrNull()?.message ?: "")) { "neither: ${neither.exceptionOrNull()?.message}" }

    // "./" and Windows separators name the same project file; other arguments and other tools are untouched.
    check(ToolArgumentAliases.canonical("./tests/test_somma.py") == "tests/test_somma.py") { "dot slash" }
    check(ToolArgumentAliases.canonical("././pkg\\util.py") == "pkg/util.py") { "separators" }
    val normalized = ToolArgumentAliases.normalize(CodeRunTool.NAME, mapOf("project" to "p", "path" to "./fib.py", "stdin" to ""))
    check(normalized == mapOf("project" to "p", "path" to "fib.py", "stdin" to "")) { "normalized: $normalized" }
    check(ToolArgumentAliases.normalize("web.fetch", mapOf("url" to "./x")) == mapOf("url" to "./x")) { "other tools keep their values" }
    check(ToolArgumentAliases.normalize("chat.search", mapOf("query" to "./x"))["query"] == "./x") { "query untouched" }

    // The debug line: field names and reasons; a value that the reason repeats is replaced.
    val line = ToolCallDiagnostics.argumentsLine(CodeRunTool.NAME, mapOf("code" to "secret = 42", "language" to "python", "path" to "tests/a.py"),
        "code.run needs exactly one of code or path, not both: got 'secret = 42' and tests/a.py")
    check("fields=[code,language,path]" in line) { line }
    check("secret" !in line && "tests/a.py" !in line && "<value>" in line) { line }
    val seen = mutableListOf<String>()
    ToolCallDiagnostics.argumentSink = { seen += it }
    ToolCallDiagnostics.argumentsRejected("project.write_file", mapOf("content" to "token-xyz"), "arguments do not match the tool schema")
    ToolCallDiagnostics.argumentSink = {}
    check(seen == listOf("Tool arguments rejected: tool=project.write_file fields=[content] reason=arguments do not match the tool schema")) { seen.toString() }
    println("Tool argument checks passed: zero-argument calls reach the name check, both-form refusal, ./ aliases, values never logged")
}
