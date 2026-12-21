package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** Quota and path refusals of project writes reach the model as readable failures, never as the bare "Tool failed.". */
fun main() {
    val alice = Identity("alice", "a", Role.USER, Scopes.user)
    val workspace = UserWorkspace()
    val project = JsonParser.parseString(workspace.projectRoute("alice", "POST", "/api/projects", """{"title":"P"}""".toByteArray())!!.body)
        .asJsonObject["id"].asString
    fun write(path: String, text: String) = workspace.ownedProjects("alice") { it.write("alice", project, path, text, null) }
    val chunk = "line of text\n".repeat(2000) // 26 000 bytes

    write("big.txt", chunk)
    val edit = ProjectEditTool(workspace)
    var grew: ToolExecution? = null; var thrown: Throwable? = null
    // Each edit appends 26 000 bytes; the file passes 256 KiB after about ten edits.
    runCatching { repeat(14) { index ->
        val current = workspace.ownedProjects("alice") { it.read("alice", project, "big.txt") }.get("content").asString
        val tail = current.takeLast(20)
        val base = ProjectBase.sha256(current)
        val result = runCatching { edit.execute(alice, mapOf("path" to "big.txt", "old_text" to tail, "new_text" to tail + chunk, "project" to project, ProjectBase.BASE_SHA to base)) { false } }
        result.onFailure { thrown = it; return@runCatching }
        if (result.getOrThrow().failed) { grew = result.getOrThrow(); return@runCatching }
    } }
    val limit = thrown
    check(limit == null || (limit is ClientSafeFailure && limit.clientMessageOr("Tool failed.").contains("256 KiB"))) { "limit message is client-safe: $limit" }
    check(limit != null || grew != null) { "the 256 KiB limit was never reached" }

    write("docs/a.txt", "a")
    val clash = ProjectWriteTool.execute(workspace, alice, mapOf("path" to "docs", "content" to "x", "project" to project))
    check(clash.failed && "folder" in clash.output) { "file over folder is a failed result: ${clash.output}" }
    val nul = ProjectWriteTool.execute(workspace, alice, mapOf("path" to "n.txt", "content" to "a\u0000b", "project" to project))
    check(nul.failed && "NUL" in nul.output) { nul.output }
    println("Project limit failure checks passed: quota and path refusals are readable failures")
}
