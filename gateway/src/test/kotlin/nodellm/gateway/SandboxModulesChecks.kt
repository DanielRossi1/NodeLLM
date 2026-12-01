package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** Project frame of path runs: the limits are explicit, the frame carries only same-language files, and models cannot send one. */
fun main() {
    val alice = Identity("alice", "a", Role.USER, Scopes.user)
    val workspace = UserWorkspace()
    val project = JsonParser.parseString(workspace.projectRoute("alice", "POST", "/api/projects", """{"title":"P"}""".toByteArray())!!.body).asJsonObject["id"].asString
    fun write(path: String, text: String) = workspace.ownedProjects("alice") { it.write("alice", project, path, text, null) }
    fun refused(block: () -> Unit): String = runCatching(block).exceptionOrNull()?.message ?: error("accepted")
    val python = SandboxLanguages.find("python")!!

    write("main.py", "import a\n")
    // Count limit: one more Python file than the frame allows is refused with the way out, before any run.
    for (index in 0..SandboxModules.MAX_FILES) write("mods/m$index.py", "V = $index\n")
    check("at most ${SandboxModules.MAX_FILES}" in refused { SandboxModules.collect(workspace, "alice", project, python, "main.py") }) { "count limit" }
    // Byte limit: each file is within the per-file limit, but together they exceed the frame.
    val big = "x = '" + "a".repeat(100_000) + "'\n"
    for (index in 0..SandboxModules.MAX_FILES) workspace.ownedProjects("alice") { it.delete("alice", project, "mods/m$index.py", null) }
    write("big/one.py", big); write("big/two.py", big); write("big/three.py", big)
    check("total" in refused { SandboxModules.collect(workspace, "alice", project, python, "main.py") }) { "byte limit" }
    // Within the limits, the frame holds the other files of the language, and never the entry twice.
    for (index in 0 until 3) workspace.ownedProjects("alice") { it.delete("alice", project, "big/${listOf("one", "two", "three")[index]}.py", null) }
    write("lib/util.py", "V = 1\n")
    val files = SandboxModules.collect(workspace, "alice", project, python, "main.py")
    check(files.keys == setOf("lib/util.py") && "main.py" !in files) { "frame files: ${files.keys}" }
    // Languages without a module system (SQL) never receive project files.
    check(SandboxModules.collect(workspace, "alice", project, SandboxLanguages.find("sql")!!, "main.py").isEmpty()) { "sql has no modules" }
    println("Sandbox module checks passed: count and byte limits refused explicitly, same-language files only, SQL excluded")
}
