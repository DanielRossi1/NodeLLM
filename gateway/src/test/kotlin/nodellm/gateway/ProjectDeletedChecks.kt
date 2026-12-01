package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonParser
import nodellm.core.*

/** Deleted files (undo of a deletion): listed while their last text is kept, unlisted once restored, owner isolated. */
fun main() {
    val workspace = UserWorkspace()
    fun call(user: String, method: String, target: String, body: String = ""): Reply = workspace.projectRoute(user, method, target, body.toByteArray())!!
    fun json(reply: Reply) = JsonParser.parseString(reply.body).asJsonObject
    fun write(base: String, path: String, content: String, expected: Long) =
        call("alice", "POST", "$base/write", """{"path":"$path","content":${Gson().toJson(content)},"expectedVersion":$expected}""")
    fun deleted(base: String) = json(call("alice", "GET", "$base/deleted")).getAsJsonArray("files").map { it.asJsonObject }

    val project = json(call("alice", "POST", "/api/projects", """{"title":"P"}""")).get("id").asString
    val base = "/api/projects/$project/files"
    check(write(base, "notes/a.md", "first", 0).status == 200 && write(base, "notes/a.md", "second", 1).status == 200)
    check(write(base, "b.md", "keep", 0).status == 200)
    check(deleted(base).isEmpty()) { "a file that exists is not listed as deleted" }

    // The delete keeps "second" as version 2, the newest retained text of notes/a.md.
    check(call("alice", "POST", "$base/delete", """{"path":"notes/a.md","expectedVersion":2}""").status == 200)
    val listed = deleted(base)
    check(listed.map { it.get("path").asString } == listOf("notes/a.md")) { listed.toString() }
    check(listed.single().get("version").asLong == 2L && listed.single().get("bytes").asLong > 0) { listed.toString() }
    check(runCatching { call("alice", "POST", "$base/deleted") }.getOrNull()?.status == 405) { "the list is read-only" }

    // Restoring puts the text back as a new version and removes the path from the list.
    val restored = call("alice", "POST", "$base/restore", """{"path":"notes/a.md","version":2}""")
    check(restored.status == 200 && json(restored).get("version").asLong == 3L) { restored.body }
    check(deleted(base).isEmpty()) { "a restored file is not listed as deleted" }
    check(json(call("alice", "POST", "$base/read", """{"path":"notes/a.md"}""")).get("content").asString == "second")

    // Owners: another user's project is not visible.
    check(runCatching { workspace.projectRoute("bob", "GET", "$base/deleted", ByteArray(0)) }.isFailure) { "cross-owner deleted list" }
    println("Project deleted-file checks passed: deleted paths with their newest retained version, restore clears the list, read-only route, owner isolation")
}
