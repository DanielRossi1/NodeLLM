package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** A missing project file is a client-safe failure that names the path and the real files; no read, edit, delete or move says "Tool failed." */
fun main() {
    val alice = Identity("alice", "a", Role.USER, Scopes.user)
    val workspace = UserWorkspace()
    val project = JsonParser.parseString(workspace.projectRoute("alice", "POST", "/api/projects", """{"title":"P"}""".toByteArray())!!.body)
        .asJsonObject["id"].asString
    fun write(path: String, text: String) = workspace.ownedProjects("alice") { it.write("alice", project, path, text, null) }
    val read = { path: String -> ProjectWriteTool.read(workspace, alice, mapOf("path" to path, "project" to project)) }
    fun failureOf(block: () -> Any?): Throwable = runCatching(block).exceptionOrNull() ?: error("accepted")

    write("utils.py", "V = 1\n")
    write("docs/notes.md", "text\n")
    val missing = failureOf { read("tests/missing.py") }
    check(missing is ClientSafeFailure && missing.clientMessage.startsWith("File not found: tests/missing.py. Existing files: ")) { "$missing" }
    check("utils.py" in missing.clientMessage && "docs/notes.md" in missing.clientMessage) { missing.message ?: "" }
    check(missing.clientMessageOr("Tool failed.") == missing.clientMessage) { "clientMessageOr keeps the text" }

    // Long projects list at most 20 paths and say how many are left.
    for (index in 0 until 25) write("bulk/f$index.txt", "x")
    val long = failureOf { read("nope.txt") }.message.orEmpty()
    val listed = long.substringAfter("Existing files: ").substringBefore(", and ").split(", ")
    check(long.endsWith(", and 7 more.") && listed.size == ProjectMissingFile.MAX_LISTED) { long }
    check(long.length < 1000) { "bounded: ${long.length}" }

    // The write-side tools return the same explicit text as failed results.
    val edit = ProjectEditTool(workspace).execute(alice, mapOf("path" to "gone.py", "old_text" to "a", "new_text" to "b", "project" to project)) { false }
    check(edit.failed && edit.output.startsWith("File not found: gone.py. Existing files: ")) { edit.output }
    val delete = ProjectDeleteTool(workspace).execute(alice, mapOf("path" to "gone.py", "project" to project)) { false }
    check(delete.failed && "File not found: gone.py" in delete.output) { delete.output }
    val move = ProjectMoveTool(workspace).execute(alice, mapOf("path" to "gone.py", "to" to "new.py", "project" to project)) { false }
    check(move.failed && "File not found: gone.py" in move.output) { move.output }

    // An empty project says so instead of an empty list.
    val empty = JsonParser.parseString(workspace.projectRoute("alice", "POST", "/api/projects", """{"title":"E"}""".toByteArray())!!.body)
        .asJsonObject["id"].asString
    val none = failureOf { ProjectWriteTool.read(workspace, alice, mapOf("path" to "x.py", "project" to empty)) }.message.orEmpty()
    check(none == "File not found: x.py. Existing files: none, the project has no files yet.") { none }
    println("Project missing-file checks passed: read, edit, delete and move name the path and the existing files, bounded to 20")
}
