package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** move_file: the same token, history and approval rules as the other project writes; an existing target needs overwrite "true". */
fun main() {
    val alice = Identity("alice", "a", Role.USER, Scopes.user)
    val workspace = UserWorkspace()
    fun call(method: String, target: String, body: String = ""): Reply = workspace.projectRoute("alice", method, target, body.toByteArray())!!
    val project = JsonParser.parseString(call("POST", "/api/projects", """{"title":"P"}""").body).asJsonObject["id"].asString
    val base = "/api/projects/$project/files"
    fun args(vararg pairs: Pair<String, String>) = mapOf("project" to project, *pairs)
    fun text(path: String): String? = runCatching { JsonParser.parseString(call("POST", "$base/read", """{"path":"$path"}""").body).asJsonObject["content"].asString }.getOrNull()
    fun write(path: String, content: String) {
        val wrote = ProjectWriteTool.execute(workspace, alice, ProjectBase.bound(workspace, alice, ProjectWriteTool.NAME, args("path" to path, "content" to content)))
        check(!wrote.failed) { wrote.output }
    }
    fun move(path: String, to: String, overwrite: String? = null): ToolExecution {
        val pairs = listOfNotNull("path" to path, "to" to to, overwrite?.let { "overwrite" to it })
        return ProjectMoveTool(workspace).execute(alice, ProjectBase.bound(workspace, alice, ProjectMoveTool.NAME, args(*pairs.toTypedArray()))) { false }
    }
    val original = "def somma(a, b):\n    return a + b\n"

    // 1. Rename keeps the content; the old path is gone and its text stays in the history.
    write("utils.py", original)
    val moved = move("utils.py", "matematica.py")
    check(!moved.failed && "Moved utils.py to matematica.py" in moved.output) { moved.output }
    check(text("matematica.py") == original && text("utils.py") == null) { "content moved" }
    val history = JsonParser.parseString(call("GET", "$base/history?path=utils.py").body).asJsonObject
    check(history.getAsJsonArray("versions").any { it.asJsonObject["version"].asLong == 1L }) { history.toString() }
    // Undo: restoring the old path brings its text back as a new version.
    check(call("POST", "$base/restore", """{"path":"utils.py","version":1}""").status == 200 && text("utils.py") == original)

    // 2. An existing target is refused and both files stay as they were.
    write("b.py", "B")
    write("c.py", "C")
    val refused = move("c.py", "b.py")
    check(refused.failed && "overwrite" in refused.output && text("b.py") == "B" && text("c.py") == "C") { refused.output }

    // 3. Explicit overwrite replaces the target; the replaced text is kept in its history.
    val replaced = move("c.py", "b.py", "true")
    check(!replaced.failed && "replacing" in replaced.output && text("b.py") == "C" && text("c.py") == null) { replaced.output }
    check(call("POST", "$base/restore", """{"path":"b.py","version":1}""").status == 200 && text("b.py") == "B")

    // 4. A proposal made against an older read is refused as a conflict, and nothing moves.
    write("d.md", "one")
    ProjectWriteTool.read(workspace, alice, args("path" to "d.md"))
    check(call("POST", "$base/write", """{"path":"d.md","content":"two","expectedVersion":${JsonParser.parseString(call("POST", "$base/read", """{"path":"d.md"}""").body).asJsonObject["version"].asLong}}""").status == 200)
    val conflict = move("d.md", "e.md")
    check(conflict.failed && "conflict" in conflict.output && text("d.md") == "two" && text("e.md") == null) { conflict.output }

    // 5. The argument shape is fixed: no content, unknown keys or non-boolean overwrite; a same-path move is refused.
    val tool = ProjectMoveTool(workspace)
    check(runCatching { tool.validate(args("path" to "a.md", "to" to "b.md", "content" to "x")) }.isFailure)
    check(runCatching { tool.validate(args("path" to "a.md", "to" to "b.md", "overwrite" to "yes")) }.isFailure)
    check(runCatching { tool.validate(args("path" to "a.md", "to" to "b.md", "overwrite" to "true")) }.isSuccess)
    check(move("d.md", "d.md").failed && text("d.md") == "two")
    println("Project move checks passed: rename keeps content and history, overwrite only when explicit, base conflicts refused, shape fixed")
}
