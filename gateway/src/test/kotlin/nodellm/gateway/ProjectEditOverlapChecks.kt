package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** Regression: edit_file refuses a passage that occurs more than once, overlapping matches included. */
fun main() {
    val alice = Identity("alice", "a", Role.USER, Scopes.user)
    val workspace = UserWorkspace()
    fun call(method: String, target: String, body: String = ""): Reply = workspace.projectRoute("alice", method, target, body.toByteArray())!!
    val project = JsonParser.parseString(call("POST", "/api/projects", """{"title":"Overlap"}""").body).asJsonObject["id"].asString
    val base = "/api/projects/$project/files"
    check(call("POST", "$base/write", """{"path":"a.txt","content":"aaa","expectedVersion":0}""").status == 200)
    // "aa" occurs at offsets 0 and 1 of "aaa": two overlapping occurrences, so the passage is ambiguous and must not be applied.
    val edit = ProjectEditTool(workspace).execute(alice, mapOf("project" to project, "path" to "a.txt", "old_text" to "aa", "new_text" to "b")) { false }
    check(edit.failed && "appears 2 times" in edit.output) { edit.output }
    val stored = JsonParser.parseString(call("POST", "$base/read", """{"path":"a.txt"}""").body).asJsonObject["content"].asString
    check(stored == "aaa") { stored }
    println("Project edit overlap checks passed: overlapping ambiguous passage refused, file unchanged")
}
