package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonParser
import nodellm.core.*

/** Model writes against the version the model read (B1), delete, list paging and the UI base token. */
fun main() {
    val alice = Identity("alice", "a", Role.USER, Scopes.user); val bob = Identity("bob", "b", Role.USER, Scopes.user)
    val workspace = UserWorkspace()
    fun call(user: String, method: String, target: String, body: String = ""): Reply = workspace.projectRoute(user, method, target, body.toByteArray())!!
    fun save(base: String, path: String, content: String, expected: Long) =
        call("alice", "POST", "$base/write", """{"path":"$path","content":${Gson().toJson(content)},"expectedVersion":$expected}""")
    fun text(base: String, path: String) = JsonParser.parseString(call("alice", "POST", "$base/read", """{"path":"$path"}""").body).asJsonObject["content"].asString
    val project = JsonParser.parseString(call("alice", "POST", "/api/projects", """{"title":"P"}""").body).asJsonObject["id"].asString
    val base = "/api/projects/$project/files"
    fun args(vararg pairs: Pair<String, String>) = mapOf("project" to project, *pairs)
    fun read(path: String) = ProjectWriteTool.read(workspace, alice, args("path" to path))
    // The arguments the broker stores: the model's values plus the server-bound token of the version it read.
    fun modelWrite(path: String, content: String) = ProjectWriteTool.execute(workspace, alice, ProjectBase.bound(workspace, alice, ProjectWriteTool.NAME, args("path" to path, "content" to content)))
    fun json(output: String) = JsonParser.parseString(output).asJsonObject

    // 1. The model reads a file: the read carries its token, which becomes the base of its next proposal.
    save(base, "docs/a.md", "one\ntwo\nthree\n", 0)
    check(read("docs/a.md").metadata["sha256"] == ProjectBase.sha256("one\ntwo\nthree\n"))
    // 2. The user saves while the model's proposal waits: the proposal is refused, the user's text stays, the change is returned.
    check(save(base, "docs/a.md", "one\n2\nthree\n", 1).status == 200)
    val refused = modelWrite("docs/a.md", "one\ntwo\nthree\nfour\n")
    val refusedJson = json(refused.output)
    check(refused.failed && refusedJson["error"].asString == "conflict" && refusedJson["currentVersion"].asLong == 2L &&
        "-two" in refusedJson["diff"].asString && "+2" in refusedJson["diff"].asString) { refused.output }
    check(text(base, "docs/a.md") == "one\n2\nthree\n")
    // 3. A retry after reading again is accepted; the result carries both tokens and the diff.
    read("docs/a.md")
    val saved = modelWrite("docs/a.md", "one\n2\nthree\nfour\n")
    val savedJson = json(saved.output)
    check(!saved.failed && savedJson["version"].asLong == 3L && savedJson["beforeSha"].asString == ProjectBase.sha256("one\n2\nthree\n") &&
        savedJson["afterSha"].asString == ProjectBase.sha256("one\n2\nthree\nfour\n") && "+four" in savedJson["diff"].asString) { saved.output }
    // 4. The server binds the token: a model argument with the same name cannot replace it.
    check(ProjectBase.bound(workspace, alice, ProjectWriteTool.NAME, args("path" to "docs/a.md", "content" to "x", "baseSha" to "forged"))["baseSha"] != "forged")
    // 5. An edit is checked against the token before its passage is searched, so a stale passage is reported as a conflict.
    read("docs/a.md")
    save(base, "docs/a.md", "one\n2\nthree\nfour\nfive\n", 3)
    val edit = ProjectEditTool(workspace).execute(alice, ProjectBase.bound(workspace, alice, ProjectEditTool.NAME,
        args("path" to "docs/a.md", "old_text" to "four", "new_text" to "FOUR")) ) { false }
    check(edit.failed && json(edit.output)["error"].asString == "conflict" && text(base, "docs/a.md").endsWith("five\n")) { edit.output }
    // 6. Delete with the current token: the file goes, its last text stays in the history and restore brings it back as a new version.
    read("docs/a.md")
    val deleted = ProjectDeleteTool(workspace).execute(alice, ProjectBase.bound(workspace, alice, ProjectDeleteTool.NAME, args("path" to "docs/a.md"))) { false }
    check(!deleted.failed && runCatching { text(base, "docs/a.md") }.isFailure) { deleted.output }
    val back = call("alice", "POST", "$base/restore", """{"path":"docs/a.md","version":4}""")
    check(back.status == 200 && JsonParser.parseString(back.body).asJsonObject["version"].asLong == 5L && text(base, "docs/a.md").endsWith("five\n")) { back.body }
    // A delete of a file that is not there is an actionable failed result, not an exception.
    check(ProjectDeleteTool(workspace).execute(alice, args("path" to "nope.md", "baseSha" to ProjectBase.ABSENT)) { false }.failed)
    // 7. UI saves may carry the base token: a stale one is refused with the current version.
    check(runCatching { call("alice", "POST", "$base/write", """{"path":"docs/a.md","content":"z","expectedVersion":5,"expectedSha256":"00"}""") }
        .exceptionOrNull()?.message?.contains("current version 5") == true)

    // 8. list_files pages through sixty-four files, with prefixes, and reveals no content.
    val listed = JsonParser.parseString(call("alice", "POST", "/api/projects", """{"title":"Many"}""").body).asJsonObject["id"].asString
    val many = "/api/projects/$listed/files"
    for (index in 0 until 64) check(call("alice", "POST", "$many/write", """{"path":"f%02d.md","content":"x","expectedVersion":0}""".format(index)).status == 200)
    fun list(vararg pairs: Pair<String, String>) = ProjectListTool(workspace).execute(alice, mapOf("project" to listed, *pairs)) { false }.output
    check("Files 1-50 of 64" in list() && "nextOffset: 50" in list() && "- f00.md (1 B)" in list()) { list() }
    check("Files 51-64 of 64" in list("offset" to "50") && "nextOffset" !in list("offset" to "50"))
    check("Files 1-4 of 4 under f6" in list("prefix" to "f6") && "f59" !in list("prefix" to "f6"))
    check(runCatching { ProjectListTool(workspace).validate(mapOf("project" to listed, "bogus" to "1")) }.isFailure)
    check(runCatching { ProjectListTool(workspace).execute(bob, mapOf("project" to listed)) { false } }.isFailure) { "another user's project" }
    println("Project concurrency checks passed: stale model write refused with diff, retry accepted with before/after tokens, server-bound token, stale edit refused, delete and restore, UI base token, list paging")
}
