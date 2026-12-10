package nodellm.gateway

import nodellm.core.ModelTool

/** Registry lookups, aliases, extension mapping, argument validation, availability gating and backward-compatible tool names. */
fun main() {
    val javascript = SandboxLanguages.find("JS")!!
    check(javascript.id == "javascript" && SandboxLanguages.find("micropython")?.id == "python" && SandboxLanguages.find("ruby") == null) { "lookup and aliases" }
    check(SandboxLanguages.byFileName("docs/a.PY")?.id == "python" && SandboxLanguages.byFileName("work/run.js")?.id == "javascript") { "extensions" }
    check(SandboxLanguages.byFileName("Makefile") == null && SandboxLanguages.byFileName("data.lue") == null) { "unknown extensions" }
    check(SandboxLanguages.byFileName("work/A.LUA")?.id == "lua" && SandboxLanguages.byFileName("db/init.sql")?.id == "sql") { "lua and sql extensions" }
    check(SandboxLanguages.find("sqlite")?.id == "sql" && SandboxLanguages.find("lua")?.id == "lua" && SandboxLanguages.find("lua")?.compiled == true) { "lua and sql ids" }
    check(SandboxLanguages.all.map { it.id }.distinct().size == SandboxLanguages.all.size && SandboxLanguages.all.all { it.compiled }) { "compiled ids" }
    val compiledIds = SandboxLanguages.all.filter { it.compiled }.map { it.id }.toSet()
    check(SandboxLanguages.adapterMismatch(compiledIds) == null) { "matching adapters report no mismatch" }
    check("[sql]" in SandboxLanguages.adapterMismatch(compiledIds - "sql")!! && "[ruby]" in SandboxLanguages.adapterMismatch(compiledIds + "ruby")!!) { "mismatch names the missing and extra ids" }

    val python = CodeRunTool.resolve(CodeRunTool.NAME, mapOf("language" to "Python", "code" to "print(1)"))
    check(python.language.id == "python" && python.code == "print(1)") { "explicit language" }
    check(runCatching { CodeRunTool.resolve(CodeRunTool.NAME, mapOf("path" to "work/main.lua", "code" to "print(7)")) }.exceptionOrNull() is IllegalArgumentException) { "path and code are exclusive" }
    check(CodeRunTool.resolve("python.execute", mapOf("code" to "print(3)")).language.id == "python") { "legacy python name" }
    check(CodeRunTool.resolve("code.execute", mapOf("code" to "print(4)")).language.id == "javascript") { "legacy JavaScript name" }
    check(runCatching { CodeRunTool.resolve("code.execute", mapOf("code" to "x", "language" to "python")) }.exceptionOrNull() is IllegalArgumentException) { "legacy names take no language" }

    fun rejected(arguments: Map<String, String>): String = runCatching { CodeRunTool.validate(CodeRunTool.NAME, arguments) }
        .exceptionOrNull()?.message ?: error("accepted: $arguments")
    check("javascript, python, lua, sql" in rejected(mapOf("language" to "ruby", "code" to "x"))) { "unknown language lists the available ones" }
    check("exactly one" in rejected(mapOf("language" to "python", "path" to "a.py", "code" to "x"))) { "language and path together" }
    check("needs language" in rejected(mapOf("code" to "x"))) { "code needs its language" }
    check("exactly one" in rejected(mapOf("language" to "python"))) { "neither code nor path" }
    check("stdin" in rejected(mapOf("language" to "python", "code" to "x", "stdin" to "in"))) { "stdin is not supported yet" }
    check("code" in rejected(mapOf("language" to "python", "code" to "x", "owner" to "master"))) { "unknown argument" }
    check("1 to 32768" in rejected(mapOf("language" to "python", "code" to ""))) { "empty code" }
    check("1 to 32768" in rejected(mapOf("language" to "python", "code" to "x".repeat(32769)))) { "oversized code" }
    check("exactly one" in rejected(mapOf("path" to "notes.txt", "code" to "x"))) { "path and code are exclusive" }
    ToolArguments.validate("code.run", mapOf("language" to "javascript","code" to "print(5)"))

    val switches = mutableListOf<Set<String>>()
    SandboxLanguages.onChange = { switches += it }
    SandboxLanguages.setEnabled("python", false)
    check(SandboxLanguages.available().map { it.id } == listOf("javascript", "lua", "sql") && switches.last() == setOf("python")) { "disabled language is not available" }
    check(runCatching { CodeRunTool.resolve(CodeRunTool.NAME, mapOf("language" to "python", "code" to "x")) }.exceptionOrNull() is ToolUnavailable) { "disabled language refuses to run" }
    check(runCatching { CodeRunTool.resolve("python.execute", mapOf("code" to "x")) }.exceptionOrNull() is ToolUnavailable) { "legacy name obeys the switch" }
    check(CodeRunTool.definitions().first { it.id == CodeRunTool.NAME }.ready && CodeRunTool.listing() == "javascript, lua, sql") { "definitions follow the switch" }
    check("python" !in CodeRunTool.schema().arguments.first().second) { "schema hides disabled language" }
    check(runCatching { SandboxLanguages.setEnabled("ruby", true) }.exceptionOrNull() is IllegalArgumentException) { "unknown language cannot be enabled" }
    SandboxLanguages.setEnabled("python", true)
    check(SandboxLanguages.isAvailable("python") && CodeRunTool.listing() == "javascript, python, lua, sql") { "re-enabled" }

    check(SandboxLanguages.find("lua")!!.note.contains("print()") && SandboxLanguages.find("sql")!!.note.contains("in-memory")) { "lua and sql notes" }
    check(SandboxLanguages.find("python")!!.note.contains("math, cmath, json") && SandboxLanguages.find("python")!!.runtime == "MicroPython 1.29.0") { "python module list" }
    // phone run: a test defined but never called printed nothing. Test files now run their test_ functions automatically; the note and the code guide say so.
    check(SandboxLanguages.find("python")!!.note.contains("every test_ function") && SandboxLanguages.find("python")!!.note.contains("unittest-style") && java.io.File("node-skills/skills/code.md").readText().contains("every `test_` function")) { "python test clause" }
    val schema: ModelTool = CodeRunTool.schema()
    val workSchema: ModelTool = CodeRunTool.schema(inWork = true)
    check(schema.name == "code.run" && schema.accepts(mapOf("language" to "python", "code" to "x")) && !schema.accepts(mapOf("path" to "a.py")) && !schema.accepts(mapOf("bogus" to "x"))) { "chat schema takes code with language only" }
    check(workSchema.accepts(mapOf("language" to "python", "code" to "x")) && workSchema.accepts(mapOf("path" to "a.py")) && !workSchema.accepts(mapOf("bogus" to "x"))) { "work schema takes code or path" }
    check(CodeRunTool.schemaFor("python.execute") == null && CodeRunTool.schemaFor("code.run")?.name == "code.run" && CodeRunTool.schemaFor("web.search") == null) { "legacy schemas by name" }
    check(ToolCallInstructions.execution().contains("code.run") && ToolCallInstructions.execution().contains("(available: javascript, python, lua, sql)")) { "execution rule lists languages" }
    println("Sandbox registry checks passed: lookups, aliases, extensions, validation, availability and legacy names")
}
