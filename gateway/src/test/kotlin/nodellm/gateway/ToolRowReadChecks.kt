package nodellm.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import nodellm.core.Identity
import nodellm.core.Role
import java.io.File

/** Regression: a chat saved with a tool row (as the browser saves it) must read back through /rows exactly as through the chat header. */
fun main() {
    val root = File("build/tool-row/archive-tests").apply { deleteRecursively(); mkdirs() }
    val workspace = UserWorkspace(root)
    fun obj(json: String) = JsonParser.parseString(json).asJsonObject
    val run = "6f1c2e2a-0d8b-4c57-9a52-2f0a7c1d9e10"
    val rows = listOf(
        obj("""{"type":"user","text":"Describe this","createdAt":1700000000000}"""),
        obj("""{"type":"tool","text":"skills.read: COMPLETED","complete":true,"runId":"$run","toolRunId":"0b1f7a3e-5c2d-4e8f-9a61-3d2c4b5a6f70","createdAt":1700000000100,
            "toolDetails":{"name":"skills.read","arguments":{"name":"charts"},"output":"Guide text","sources":[],"bound":{},"state":"COMPLETED","approval":"AUTHORIZED","startedAt":1700000000100,"endedAt":1700000000900}}"""),
        obj("""{"type":"assistant","text":"A desk.","complete":true,"runId":"$run","createdAt":1700000001000,"finishReason":"STOP",
            "timings":{"prefillMs":23041,"decodeMs":6730,"promptTokens":1376,"completionTokens":65,"prefixSource":0}}"""))
    // Small chats are saved whole (legacy record) and have no paged manifest: /rows used to answer 400 "Invalid personal data" for them.
    val legacy = workspace.saveChat("u", null, JsonObject().apply { addProperty("title", "Legacy"); add("messages", com.google.gson.JsonArray().apply { rows.forEach { add(it) } }) })
    val routes = WorkspaceRoutes(workspace); val owner = Identity("u", "test", Role.USER, setOf("inference:submit", "jobs:read", "jobs:cancel"))
    fun call(method: String, path: String, body: String = "") = routes.handle(owner, method, path, "application/json", body.toByteArray())!!
    fun types(reply: Reply) = JsonParser.parseString(reply.body).asJsonObject.getAsJsonArray("messages").map { it.asJsonObject.get("type").asString }
    val id = legacy.get("id").asString
    check(call("GET", "/api/chats/$id").status == 200)
    check(call("GET", "/api/chats/$id/rows/0").also { check(it.status == 200) { "legacy rows answered ${it.status}: ${it.body}" } }.let(::types) == listOf("user", "tool", "assistant"))
    check(call("GET", "/api/chats/$id/rows/1").status == 400)
    check(call("POST", "/api/chats/$id/messages", """{"expectedVersion":0,"messages":[]}""").status == 409)
    check(call("GET", "/api/chats/00000000-0000-4000-8000-000000000000/rows/0").status == 404)
    // The same rows in a paged chat read back identically, and a migrated legacy chat is paged.
    val header = workspace.createPaged("u", "Paged"); val paged = header.get("id").asString
    workspace.appendRows("u", paged, header.get("version").asLong, rows)
    check(types(call("GET", "/api/chats/$paged/rows/0")) == listOf("user", "tool", "assistant"))
    workspace.migrate("u", id); check(types(call("GET", "/api/chats/$id/rows/0")) == listOf("user", "tool", "assistant"))
    println("Tool row read checks passed: legacy and paged chats with a tool row answer /rows; mutations on a legacy chat answer 409")
}
