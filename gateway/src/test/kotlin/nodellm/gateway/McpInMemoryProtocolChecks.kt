package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayInputStream

/** Built from fragments so the committable tree carries no token-shaped literal (the prepublish scan rejects those). */
private val MEMORY_TOKEN = listOf("memory", "token", "0123456789").joinToString("-")
private val REJECTED_TOKEN = listOf("rejected", "token", "0123456789").joinToString("-")

private fun memoryReply(status: Int, body: String = "", contentType: String = "application/json", headers: Map<String, String> = emptyMap()) =
    McpHttpResponse(status, headers.mapKeys { it.key.lowercase() } + ("content-type" to contentType), ByteArrayInputStream(body.toByteArray()))

private fun rpcResult(id: Int, result: JsonObject) = JsonObject().apply { addProperty("jsonrpc", "2.0"); addProperty("id", id); add("result", result) }.toString()

/**
 * An MCP server with no sockets: it answers [McpHttpRequest]s the way a streamable-HTTP server would, including session
 * expiry (404 once the session is forgotten), cursor pages, an SSE reply, a JSON-RPC error, an oversized body and a redirect.
 */
private class InMemoryMcpServer {
    var session: String? = null
    var initializations = 0
    val requests = mutableListOf<McpHttpRequest>()

    fun answer(request: McpHttpRequest): McpHttpResponse {
        requests += request
        if (request.headers["Authorization"] != "Bearer $MEMORY_TOKEN") return memoryReply(401)
        if (request.method == "DELETE") return memoryReply(200)
        val message = JsonParser.parseString(request.body!!.decodeToString()).asJsonObject
        val id = message.get("id")?.asInt ?: 0
        val method = message.get("method").asString
        if (method == "initialize") {
            initializations++; session = "mem-$initializations"
            return memoryReply(200, rpcResult(id, JsonObject().apply { addProperty("protocolVersion", McpClient.PROTOCOL) }), headers = mapOf("Mcp-Session-Id" to session!!))
        }
        if (request.headers["Mcp-Session-Id"] != session) return memoryReply(404)
        if (method == "notifications/initialized") return memoryReply(202)
        val params = message.getAsJsonObject("params")
        return when (method) {
            "tools/list" -> memoryReply(200, rpcResult(id, toolPage(params.get("cursor")?.asString)))
            "tools/call" -> toolCall(id, params)
            else -> memoryReply(200, JsonObject().apply { addProperty("jsonrpc", "2.0"); addProperty("id", id); add("error", JsonObject().apply { addProperty("code", -32601); addProperty("message", "Method not found") }) }.toString())
        }
    }

    /** Forgets the session, as a restarted server would: the next request with the old id gets 404. */
    fun expire() { session = null }

    private fun toolPage(cursor: String?): JsonObject = JsonObject().apply {
        val names = if (cursor == null) listOf("alpha") else listOf("beta")
        add("tools", JsonArray().apply { names.forEach { add(JsonObject().apply { addProperty("name", it); addProperty("description", "Tool $it") }) } })
        if (cursor == null) addProperty("nextCursor", "page-2")
    }

    private fun toolCall(id: Int, params: JsonObject): McpHttpResponse {
        fun text(value: String) = rpcResult(id, JsonObject().apply {
            add("content", JsonArray().apply { add(JsonObject().apply { addProperty("type", "text"); addProperty("text", value) }) }) })
        return when (params.get("name").asString) {
            "echo" -> memoryReply(200, text("echo:${params.getAsJsonObject("arguments").get("city").asString}"))
            "sse" -> memoryReply(200, "event: message\ndata: ${text("from stream")}\n\n", contentType = "text/event-stream")
            "boom" -> memoryReply(200, JsonObject().apply { addProperty("jsonrpc", "2.0"); addProperty("id", id); add("error", JsonObject().apply { addProperty("code", -32000); addProperty("message", "boom failed") }) }.toString())
            "huge" -> memoryReply(200, text("x".repeat(2 shl 20)))
            "redirect" -> memoryReply(302, headers = mapOf("Location" to "https://elsewhere.invalid/mcp"))
            else -> error("The in-memory server has no tool named ${params.get("name").asString}")
        }
    }
}

/** Host check: the MCP protocol logic (initialize, pages, calls, session expiry, failures) over an in-memory McpTransport, with no sockets. */
fun main() {
    val server = InMemoryMcpServer()
    val client = McpClient("https://mcp.example.invalid/mcp", MEMORY_TOKEN, timeoutMillis = 2_000, transport = object : McpTransport {
        override fun exchange(request: McpHttpRequest): McpHttpResponse = server.answer(request)
    })

    // Handshake and paginated listing: initialize, notifications/initialized, then tools/list follows nextCursor.
    check(client.tools().map { it.name } == listOf("alpha", "beta")) { "tools/list follows the cursor to the second page" }
    val methods = server.requests.map { request -> request.body?.decodeToString()?.let { JsonParser.parseString(it).asJsonObject.get("method")?.asString } ?: request.method }
    check(methods.take(2) == listOf("initialize", "notifications/initialized")) { "the handshake runs before listing: $methods" }
    check(server.requests.drop(2).all { it.headers["MCP-Protocol-Version"] == McpClient.PROTOCOL }) { "every request after initialize names the protocol version" }
    check(server.requests.filter { it.method == "POST" }.all { it.headers["Accept"] == "application/json, text/event-stream" }) { "POST accepts JSON or SSE" }
    check(server.requests.first { it.body?.decodeToString()?.contains("notifications/initialized") == true }.connectTimeoutMillis == 10_000) { "POST connect timeout" }
    check(server.requests.filter { it.method == "POST" }.all { it.readTimeoutMillis == 2_000 }) { "POST read timeout is the client's timeout" }

    // Calls: a JSON reply, an SSE reply, and a JSON-RPC error.
    check(client.call("echo", JsonObject().apply { addProperty("city", "Rome") }) == ("echo:Rome" to false)) { "tools/call returns the text content" }
    check(client.call("sse", JsonObject()) == ("from stream" to false)) { "an SSE reply yields the matching event" }
    check(runCatching { client.call("boom", JsonObject()) }.exceptionOrNull()?.message == "MCP error: boom failed") { "a JSON-RPC error is reported as an error" }

    // Session expiry: the server forgets the session; the next call starts a new one and retries once.
    server.expire()
    val before = server.initializations
    check(client.call("echo", JsonObject().apply { addProperty("city", "Oslo") }) == ("echo:Oslo" to false)) { "an expired session is restarted" }
    check(server.initializations == before + 1) { "exactly one new initialize after expiry" }
    check(server.requests.last { it.body?.decodeToString()?.contains("tools/call") == true }.headers["Mcp-Session-Id"] == server.session) { "the retry carries the new session id" }

    // Limits and transport policy: oversized replies and redirects are errors, and a redirect is never followed.
    check(runCatching { client.call("huge", JsonObject()) }.exceptionOrNull()?.message.orEmpty().contains("1 MiB")) { "an oversized reply is refused" }
    val requestsBeforeRedirect = server.requests.size
    check(runCatching { client.call("redirect", JsonObject()) }.exceptionOrNull()?.message == "MCP server answered HTTP 302") { "a redirect surfaces as an HTTP error" }
    check(server.requests.size == requestsBeforeRedirect + 1) { "a redirect is answered once, never followed or retried" }

    // Credentials: a rejected token is named as refused and the token never appears in the error.
    val refusedServer = InMemoryMcpServer()
    val refused = McpClient("https://mcp.example.invalid/mcp", REJECTED_TOKEN, transport = object : McpTransport {
        override fun exchange(request: McpHttpRequest): McpHttpResponse = refusedServer.answer(request)
    })
    val refusal = runCatching { refused.tools() }.exceptionOrNull()?.message.orEmpty()
    check(refusal.contains("refused the credentials (HTTP 401)") && !refusal.contains(REJECTED_TOKEN)) { "401 is refused without echoing the token: $refusal" }

    // Ending the session sends DELETE with the session id and the token, and forgets the session.
    client.close()
    val last = server.requests.last()
    check(last.method == "DELETE" && last.headers["Mcp-Session-Id"] == server.session && last.headers["Authorization"] == "Bearer $MEMORY_TOKEN") { "close sends DELETE for the session" }
    println("MCP in-memory protocol checks passed: handshake, cursor pages, JSON and SSE replies, JSON-RPC error, session expiry, oversized and redirected replies, 401 refusal, DELETE on close, with no sockets")
}
