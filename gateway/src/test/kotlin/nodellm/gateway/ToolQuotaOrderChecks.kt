package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** A run refused by the client quota is refused before its project file is read: the refusal is the quota, not a missing file. */
fun main() {
    val alice = Identity("alice", "a", Role.USER, Scopes.user)
    val workspace = UserWorkspace()
    val project = JsonParser.parseString(workspace.projectRoute("alice", "POST", "/api/projects", """{"title":"P"}""".toByteArray())!!.body).asJsonObject["id"].asString
    val tool = CodeRunTool.NAME
    val broker = ToolBroker(ToolPolicy(mapOf(tool to Decision.ASK)), object : ToolExecutor {
        override fun definitions() = CodeRunTool.definitions()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = ToolExecution("ok")
    }, { true }, projects = workspace)
    repeat(4) { broker.submit(alice, tool, mapOf("language" to "python", "code" to "print($it)")) }
    val refusal = runCatching { broker.submit(alice, tool, mapOf("project" to project, "path" to "missing.py")) }.exceptionOrNull()
    broker.close()
    check(refusal is QueueFull) { "a run over the client quota is refused before its file is read: $refusal" }
    println("Tool quota order checks passed: a quota refusal precedes the project file read")
}
