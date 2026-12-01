package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonObject
import java.io.File
import nodellm.gateway.WorkspaceToolDetails

// Records shaped exactly as web/tool-history.js and web/tool-display.js write them (phone failure).
fun main() {
    val gson = Gson()
    fun obj(json: String) = gson.fromJson(json, JsonObject::class.java)
    val cases = linkedMapOf(
        "code.run success with stdout and empty stderr" to obj("""{"type":"tool","text":"code.run: COMPLETED","complete":true,"runId":"6f1c2e2a-0d8b-4c57-9a52-2f0a7c1d9e10","toolRunId":"0b1f7a3e-5c2d-4e8f-9a61-3d2c4b5a6f70","createdAt":1700000000000,"toolDetails":{"name":"code.run","arguments":{"language":"python","code":"print(1)"},"output":"0 1 1 2 3 5 8 13 21 34","stdout":"0 1 1 2 3 5 8 13 21 34\n","stderr":"","sources":[],"state":"COMPLETED","approval":"AUTHORIZED","startedAt":1700000000100,"endedAt":1700000000900}}"""),
        "code.run failed with stderr" to obj("""{"type":"tool","text":"code.run: FAILED","complete":true,"runId":"6f1c2e2a-0d8b-4c57-9a52-2f0a7c1d9e10","toolRunId":"0b1f7a3e-5c2d-4e8f-9a61-3d2c4b5a6f71","createdAt":1700000000000,"toolDetails":{"name":"code.run","arguments":{"path":"fib.py"},"output":"Traceback","failed":true,"stderr":"Traceback (most recent call last)","sources":[],"truncated":false,"state":"FAILED","approval":"AUTHORIZED","startedAt":1700000000100,"endedAt":1700000000900}}"""),
        "project.write_file pending approval with arguments" to obj("""{"type":"tool","text":"project.write_file: WAITING_APPROVAL","complete":false,"runId":"6f1c2e2a-0d8b-4c57-9a52-2f0a7c1d9e10","toolRunId":"0b1f7a3e-5c2d-4e8f-9a61-3d2c4b5a6f72","createdAt":1700000000000,"toolDetails":{"name":"project.write_file","arguments":{"project":"3c9d2f10-7a4b-4e21-8f6d-9b0a1c2d3e4f","path":"fib.py","content":"a = 0\nb = 1\n"},"sources":[],"state":"WAITING_APPROVAL","approval":"PENDING","startedAt":1700000000100}}"""),
        "project.write_file completed with change metadata and nulls" to obj("""{"type":"tool","text":"project.write_file: COMPLETED","complete":true,"runId":"6f1c2e2a-0d8b-4c57-9a52-2f0a7c1d9e10","toolRunId":"0b1f7a3e-5c2d-4e8f-9a61-3d2c4b5a6f73","createdAt":1700000000000,"toolDetails":{"name":"project.write_file","arguments":{"project":"3c9d2f10-7a4b-4e21-8f6d-9b0a1c2d3e4f","path":"fib.py","content":"a = 0"},"output":"Wrote fib.py","sources":[],"change":{"path":"fib.py","version":null,"beforeSha":null,"afterSha":"ab12","diff":"@@ -0,0 +1 @@\n+a = 0","diffTruncated":false},"state":"COMPLETED","approval":"AUTHORIZED","startedAt":1700000000100,"endedAt":1700000000900}}"""),
        "assistant reasoning block" to obj("""{"type":"assistant","text":"Ecco il file.","complete":true,"reasoning":"Plan the loop.","reasoningTruncated":false,"reasoningPrefilled":false,"toolReasoningPrefilled":true,"outputStarted":true,"finishReason":"STOP","createdAt":1700000001000}"""),
    )
    val failures = cases.mapNotNull { (name, row) ->
        runCatching { WorkspaceMessage.validate(row) }.exceptionOrNull()?.let { "$name -> ${it.javaClass.simpleName}: ${it.message}" }
    }
    failures.forEach { println("FAIL $it") }
    val root = File("build/work-display-history/checks-${System.nanoTime()}").apply { mkdirs() }
    val store = UserWorkspace(root)
    val chat = JsonObject().apply { addProperty("title", "Fibonacci"); add("messages", com.google.gson.JsonArray().apply { cases.values.forEach { add(it) } }) }
    runCatching { store.saveChat("anna", null, chat) }.exceptionOrNull()?.let { println("SAVE FAIL ${it.javaClass.simpleName}: ${it.message}") }
    root.deleteRecursively()
    check(failures.isEmpty()) { "${failures.size} record(s) rejected" }
    // Every rejection names the field: the path is reported, the value is never echoed.
    val expectedPaths = linkedMapOf<String, Pair<(JsonObject) -> Unit, String>>(
        "unknown tool detail" to ({ row: JsonObject -> row.getAsJsonObject("toolDetails").addProperty("execute", "rm -rf /") } to "toolDetails.execute"),
        "stdout too large" to ({ row: JsonObject -> row.getAsJsonObject("toolDetails").addProperty("stdout", "x".repeat(32769)) } to "toolDetails.stdout"),
        "change with extra key" to ({ row: JsonObject -> row.getAsJsonObject("toolDetails").getAsJsonObject("change").addProperty("extra", 1) } to "toolDetails.change.extra"),
        "change version negative" to ({ row: JsonObject -> row.getAsJsonObject("toolDetails").getAsJsonObject("change").addProperty("version", -1) } to "toolDetails.change.version"),
        "failed not boolean" to ({ row: JsonObject -> row.getAsJsonObject("toolDetails").addProperty("failed", "yes") } to "toolDetails.failed"),
        "unknown message key" to ({ row: JsonObject -> row.addProperty("approvalCall", true) } to "approvalCall"),
        "reasoning on a user message" to ({ row: JsonObject -> row.addProperty("type", "user") } to "reasoning"),
    )
    val named = expectedPaths.map { (name, case) ->
        val (mutate, path) = case
        val row = cases.values.elementAt(if (name == "reasoning on a user message") 4 else if (name.startsWith("change")) 3 else 0).deepCopy()
        mutate(row)
        val error = runCatching { WorkspaceMessage.validate(row) }.exceptionOrNull() as? WorkspaceFieldInvalid
        check(error != null && error.path == path) { "$name: expected path $path, got ${error?.path ?: "no field error"}" }
        check(error.message?.contains("x".repeat(40)) != true) { "$name: the message must not echo values" }
        name
    }
    // Unknown fields saved through the chat route are named with the message index.
    val routeRoot = File("build/work-display-history/route-${System.nanoTime()}").apply { mkdirs() }
    val bad = obj("""{"type":"tool","text":"code.run: COMPLETED","complete":true,"toolDetails":{"name":"code.run","arguments":{"language":"javascript","code":"1"},"state":"COMPLETED","approval":"AUTHORIZED","startedAt":1700000000100,"execute":true}}""")
    val message = runCatching { UserWorkspace(routeRoot).saveChat("anna", null, JsonObject().apply { addProperty("title", "Route"); add("messages", com.google.gson.JsonArray().apply { add(obj("""{"type":"user","text":"hi"}""")); add(bad) }) }) }.exceptionOrNull()
    routeRoot.deleteRecursively()
    check(message is WorkspaceFieldInvalid && message.path == "messages[1].toolDetails.execute") { "route path: ${message?.message}" }
    // A card at the node limit is accepted; one byte over is refused.
    val big = obj("""{"type":"tool","text":"code.run: COMPLETED","complete":true,"toolDetails":{"name":"code.run","arguments":{"language":"javascript","code":"print(1)"},"state":"COMPLETED","approval":"AUTHORIZED","startedAt":1700000000100,"output":"o","stdout":"","stderr":"","sources":[],"change":{"path":"a.py","version":3,"beforeSha":null,"afterSha":"ab","diff":"","diffTruncated":false}}}""")
    val details = big.getAsJsonObject("toolDetails")
    details.addProperty("stdout", "s".repeat(20000)); details.addProperty("stderr", "e".repeat(20000))
    details.getAsJsonObject("change").addProperty("diff", "d".repeat(12000))
    check(Gson().toJson(details).toByteArray().size <= WorkspaceToolDetails.MAX_BYTES) { "fixture must sit under the card limit" }
    WorkspaceMessage.validate(big)
    details.getAsJsonObject("change").addProperty("diff", "d".repeat(12000 + (WorkspaceToolDetails.MAX_BYTES - Gson().toJson(details).toByteArray().size) + 1))
    check(runCatching { WorkspaceMessage.validate(big) }.exceptionOrNull() is WorkspaceFieldInvalid) { "over the card limit must be refused" }
    println("Work display record checks passed: ${cases.size} saved shapes accepted; named rejections: ${named.joinToString()}")
}
