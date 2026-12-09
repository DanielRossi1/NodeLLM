package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** Work project files as code runs: path runs, unknown paths, language agreement, exactly one of code or path, chat refusal. */
fun main() {
    val alice = Identity("alice", "a", Role.USER, Scopes.user); val bob = Identity("bob", "b", Role.USER, Scopes.user)
    val workspace = UserWorkspace()
    val project = JsonParser.parseString(workspace.projectRoute("alice", "POST", "/api/projects", """{"title":"P"}""".toByteArray())!!.body).asJsonObject["id"].asString
    val source = "for a, b in [(0, 1)]:\n    print(a)\n"
    workspace.ownedProjects("alice") { it.write("alice", project, "fib.py", source, null) }
    workspace.ownedProjects("alice") { it.write("alice", project, "notes.txt", "plain text", null) }
    fun refused(block: () -> Unit): String = runCatching(block).exceptionOrNull()?.message ?: error("accepted")
    val tool = CodeRunTool.NAME

    // Path run: the current content and the language from the extension reach the sandbox as plain code.
    val inlined = CodeRunSource.inline(tool, workspace, alice, mapOf("project" to project, "path" to "fib.py"))
    check(inlined.keys == setOf("code", "language", CodeRunTool.MODULES) && inlined["code"] == source && inlined["language"] == "python") { "path run reads the current file: $inlined" }
    check(inlined[CodeRunTool.MODULES] == "0 6\nfib.py") { "the frame names the entry file only: ${inlined[CodeRunTool.MODULES]}" }
    check(CodeRunTool.resolve(tool, inlined).language.id == "python") { "inlined run resolves" }
    check(CodeRunTool.resolve(tool, inlined).modules == inlined[CodeRunTool.MODULES]) { "the frame reaches the runner" }
    check(CodeRunSource.inline(tool, workspace, alice, mapOf("project" to project, "path" to "fib.py", "language" to "Python")).get("language") == "python") { "agreeing language" }
    check(CodeRunTool.schemaFor(tool, inWork = true)!!.description.contains("path alone to run a saved Work project file")) { "Work description" }
    check(CodeRunTool.schemaFor(tool, inWork = true)!!.description.contains("never both")) { "Work description says never both" }
    check(!CodeRunTool.schemaFor(tool)!!.description.contains("project file pass its path")) { "chat description has no project file form" }

    // Mismatched language, unknown path, unsupported extension and another user's project are refused with a fix.
    check("does not match" in refused { CodeRunSource.inline(tool, workspace, alice, mapOf("project" to project, "path" to "fib.py", "language" to "lua")) }) { "mismatch" }
    check("No project file" in refused { CodeRunSource.inline(tool, workspace, alice, mapOf("project" to project, "path" to "missing.py")) }) { "unknown path" }
    check("No sandbox language" in refused { CodeRunSource.inline(tool, workspace, alice, mapOf("project" to project, "path" to "notes.txt")) }) { "no language" }
    check("No project file" in refused { CodeRunSource.inline(tool, workspace, bob, mapOf("project" to project, "path" to "fib.py")) }) { "other user cannot read the file" }
    CodeRunTool.validate(tool, mapOf("project" to project, "path" to "missing.py")) // admission checks shape and language; content is read at run time

    // Exactly one of code or path; a path with no project (chat) is refused with the way out.
    check("exactly one" in refused { CodeRunTool.validate(tool, mapOf("project" to project, "path" to "fib.py", "code" to "print(1)", "language" to "python")) }) { "both" }
    check("exactly one" in refused { CodeRunTool.validate(tool, mapOf("language" to "python")) }) { "neither" }
    check("Work project" in refused { CodeRunTool.validate(tool, mapOf("path" to "fib.py")) }) { "chat admission" }
    check("Work project" in refused { CodeRunSource.inline(tool, workspace, alice, mapOf("path" to "fib.py")) }) { "chat run" }
    // Imports: the other project files of the same language follow the entry, sorted by path; other languages are not sent.
    workspace.ownedProjects("alice") { it.write("alice", project, "pkg/util.py", "V = 1\n", null) }
    workspace.ownedProjects("alice") { it.write("alice", project, "app.lua", "print(1)\n", null) }
    val withModules = CodeRunSource.inline(tool, workspace, alice, mapOf("project" to project, "path" to "fib.py"))[CodeRunTool.MODULES]!!
    check(withModules == SandboxModules.frame("fib.py", mapOf("pkg/util.py" to "V = 1\n"))) { "python imports: ${withModules.take(80)}" }
    check(!withModules.contains("app.lua")) { "other languages stay out of the frame" }
    // The model cannot send a frame: its own modules argument is refused at admission, and the frame is never accepted from it.
    check("does not take a modules" in refused { CodeRunTool.validate(tool, mapOf("project" to project, "path" to "fib.py", "modules" to "0 0\n")) }) { "model frame refused" }
    check("does not take a modules" in refused { CodeRunTool.validate(tool, mapOf("code" to "print(1)", "language" to "python", "modules" to "0 0\n")) }) { "model frame refused for code" }
    // SQL has no module system: a path run of a .sql file (when it exists) carries no frame; the limits are explicit.
    check(SandboxLanguages.find("sql")!!.modules.not()) { "sql has no modules" }
    check(runCatching { SandboxModules.frame("a.py", emptyMap()) }.isSuccess && SandboxModules.frame("a.py", emptyMap()) == "0 4\na.py") { "empty frame" }
    // Both forms with the file's own text: the file is the source. Other code, or another owner, keeps the pair and is refused.
    val sameText = mapOf("project" to project, "path" to "fib.py", "code" to source + "\r\n")
    check(CodeRunSource.reconciled(tool, workspace, alice, sameText) == mapOf("project" to project, "path" to "fib.py")) { "file text drops code" }
    check(CodeRunSource.reconciled(tool, workspace, bob, sameText) == sameText) { "other owner keeps the pair" }
    val differs = mapOf("project" to project, "path" to "fib.py", "code" to "print(1)", "language" to "python")
    check(CodeRunSource.reconciled(tool, workspace, alice, differs) == differs) { "different code is kept" }
    val broker = ToolBroker(ToolPolicy(mapOf(tool to Decision.ALLOW)), object : ToolExecutor {
        override fun definitions() = CodeRunTool.definitions()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = ToolExecution("ok")
    }, { true }, projects = workspace)
    check(runCatching { broker.submit(alice, tool, sameText) }.isSuccess) { "broker admits the file run with its own text" }
    check("exactly one" in refused { broker.submit(alice, tool, differs) }) { "broker refuses different code with a path" }
    broker.close()
    // Regression: the advertised source size was a fixed "32 KiB"; it now comes from the real per-language limits.
    val advertised = CodeRunTool.schema().argumentDescription
    val real = SandboxLanguages.available().map { it.limits.sourceBytes }.toSet()
    check(real.size != 1 || advertised.contains("at most ${real.first() / 1024} KiB")) { "advertised limit must match the real one: $advertised" }
    check(real.size == 1 || SandboxLanguages.available().all { advertised.contains("for ${it.id}") }) { "limits differ per language: $advertised" }
    println("Code run from project files passed: path run, unknown path, language agreement, exactly one of code or path, chat refusal")
}
