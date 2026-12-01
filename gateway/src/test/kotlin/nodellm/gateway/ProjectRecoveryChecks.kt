package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** Project recovery after deletes, moves and stale tokens: a missing file is named as missing, a move onto an identical file
 *  removes only the source, a conflicting move gives the exact retry, and a deleted text stays restorable. */
fun main() {
    val alice = Identity("alice", "a", Role.USER, Scopes.user)
    val workspace = UserWorkspace()
    fun call(method: String, target: String, body: String = ""): Reply = workspace.projectRoute("alice", method, target, body.toByteArray())!!
    val project = JsonParser.parseString(call("POST", "/api/projects", """{"title":"P"}""").body).asJsonObject["id"].asString
    val base = "/api/projects/$project/files"
    fun args(vararg pairs: Pair<String, String>) = mapOf("project" to project, *pairs)
    fun bound(tool: String, vararg pairs: Pair<String, String>) = ProjectBase.bound(workspace, alice, tool, args(*pairs))
    fun text(path: String): String? = runCatching { JsonParser.parseString(call("POST", "$base/read", """{"path":"$path"}""").body).asJsonObject["content"].asString }.getOrNull()
    fun write(path: String, content: String) = ProjectWriteTool.execute(workspace, alice, bound(ProjectWriteTool.NAME, "path" to path, "content" to content))
        .also { check(!it.failed) { it.output } }
    fun read(path: String) = ProjectWriteTool.read(workspace, alice, args("path" to path))
    fun delete(path: String) = ProjectDeleteTool(workspace).execute(alice, bound(ProjectDeleteTool.NAME, "path" to path)) { false }
    fun move(path: String, to: String, overwrite: String? = null) = ProjectMoveTool(workspace).execute(alice,
        bound(ProjectMoveTool.NAME, *listOfNotNull("path" to path, "to" to to, overwrite?.let { "overwrite" to it }).toTypedArray())) { false }
    fun historyVersions(path: String) = JsonParser.parseString(call("GET", "$base/history?path=$path").body).asJsonObject.getAsJsonArray("versions")

    // 1. The model read a file and the user deleted it in the UI: the model's next write creates it, it does not report a conflict.
    write("notes.md", "one")
    read("notes.md")
    check(call("POST", "$base/delete", """{"path":"notes.md","expectedVersion":1}""").status == 200 && text("notes.md") == null)
    val recreated = write("notes.md", "two")
    check(!recreated.failed && text("notes.md") == "two") { recreated.output }

    // 2. The model deleted a file it read, then wrote the same path again: the old token is forgotten, the write is a create.
    write("x.py", "print(1)")
    read("x.py")
    check(!delete("x.py").failed && text("x.py") == null)
    val again = write("x.py", "print(2)")
    check(!again.failed && text("x.py") == "print(2)") { again.output }

    // 3. A stale token for a file that is gone is named as gone, with the files that exist.
    write("gone.py", "g")
    read("gone.py")
    check(call("POST", "$base/delete", """{"path":"gone.py","expectedVersion":1}""").status == 200)
    val stale = delete("gone.py")
    check(stale.failed && "gone.py does not exist (deleted or never created). Existing files:" in stale.output) { stale.output }

    // 4. A move onto a file with identical text removes only the source; the source text stays in its history.
    write("a.txt", "same"); write("b.txt", "same")
    val dropped = move("a.txt", "b.txt")
    check(!dropped.failed && "a.txt was removed because b.txt already has identical content" in dropped.output &&
        text("a.txt") == null && text("b.txt") == "same") { dropped.output }
    check(historyVersions("a.txt").any { it.asJsonObject["version"].asLong == 1L }) { "a.txt history missing" }

    // 5. A move onto different text is refused; the message names both files, their sizes and hashes, and the exact retry.
    write("c.txt", "one"); write("d.txt", "two")
    val clash = move("c.txt", "d.txt")
    check(clash.failed && "project.move_file path=c.txt to=d.txt overwrite=true" in clash.output && "c.txt has 3 bytes" in clash.output &&
        "d.txt has 3 bytes" in clash.output && text("c.txt") == "one" && text("d.txt") == "two") { clash.output }
    val retried = move("c.txt", "d.txt", "true")
    check(!retried.failed && text("d.txt") == "one" && text("c.txt") == null) { retried.output }

    // 6. A deleted text is kept in the history and can be restored as a new version.
    write("keep.md", "precious")
    check(!delete("keep.md").failed && text("keep.md") == null)
    check(call("POST", "$base/restore", """{"path":"keep.md","version":1}""").status == 200 && text("keep.md") == "precious")
    println("Project recovery checks passed: stale tokens create or name the missing file, identical moves drop the source, conflicts give the retry, deletes stay restorable")
}
