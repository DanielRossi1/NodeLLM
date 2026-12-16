package nodellm.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Loopback streamable-HTTP MCP server for host checks: real sockets, Bearer auth, and one tool per failure mode.
 * lookup: text answer. fail: isError result. malformed: body is not JSON. huge: 2 MiB text. slow: answers after 2 s.
 * Everything it returns is synthetic.
 */
internal class McpLoopFakeServer(private val token: String) : AutoCloseable {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    /** Tool names the server executed, in order: a refused or unapproved call must leave this empty. */
    val calls = CopyOnWriteArrayList<String>()
    val url: String get() = "http://127.0.0.1:${server.address.port}/mcp"

    init {
        server.createContext("/mcp") { exchange -> runCatching { handle(exchange) }.onFailure { respond(exchange, 500, "") } }
        server.executor = Executors.newCachedThreadPool { task -> Thread(task, "mcp-loop-fake").apply { isDaemon = true } }
        server.start()
    }

    private fun handle(exchange: HttpExchange) {
        if (exchange.requestHeaders.getFirst("Authorization") != "Bearer $token") return respond(exchange, 401, "")
        if (exchange.requestMethod == "DELETE") return respond(exchange, 200, "")
        val request = JsonParser.parseString(exchange.requestBody.readBytes().decodeToString()).asJsonObject
        val id = request.get("id")
        when (request.get("method").asString) {
            "initialize" -> respond(exchange, 200, rpc(id, JsonObject().apply {
                addProperty("protocolVersion", McpClient.PROTOCOL); add("capabilities", JsonObject()); add("serverInfo", JsonObject().apply { addProperty("name", "loop-fake") }) }), SESSION)
            "notifications/initialized" -> respond(exchange, 202, "")
            "tools/list" -> respond(exchange, 200, rpc(id, JsonObject().apply { add("tools", tools()) }))
            "tools/call" -> call(exchange, id, request.getAsJsonObject("params"))
            else -> respond(exchange, 200, rpcError(id, -32601, "Method not found"))
        }
    }

    private fun call(exchange: HttpExchange, id: com.google.gson.JsonElement?, params: JsonObject) {
        val name = params.get("name").asString
        val arguments = params.getAsJsonObject("arguments") ?: JsonObject()
        calls += name
        when (name) {
            "lookup" -> respond(exchange, 200, rpc(id, result("Sunny in ${arguments.get("city")?.asString ?: "nowhere"}", false)))
            "fail" -> respond(exchange, 200, rpc(id, result("Synthetic tool failure", true)))
            "malformed" -> respond(exchange, 200, "{\"jsonrpc\": \"2.0\", \"id\": ")
            "huge" -> respond(exchange, 200, rpc(id, result("x".repeat(2 shl 20), false)))
            "slow" -> { Thread.sleep(2_000); respond(exchange, 200, rpc(id, result("late", false))) }
            else -> respond(exchange, 200, rpcError(id, -32602, "Unknown tool"))
        }
    }

    private fun tools() = com.google.gson.JsonArray().apply {
        for (name in listOf("lookup", "fail", "malformed", "huge", "slow")) add(JsonObject().apply {
            addProperty("name", name); addProperty("description", "Synthetic $name tool")
            add("inputSchema", JsonParser.parseString("""{"type":"object","properties":{"city":{"type":"string","description":"City"}}}"""))
        })
    }
    private fun result(text: String, isError: Boolean) = JsonObject().apply {
        add("content", com.google.gson.JsonArray().apply { add(JsonObject().apply { addProperty("type", "text"); addProperty("text", text) }) })
        addProperty("isError", isError)
    }
    private fun rpc(id: com.google.gson.JsonElement?, result: JsonObject) = JsonObject().apply { addProperty("jsonrpc", "2.0"); add("id", id); add("result", result) }.toString()
    private fun rpcError(id: com.google.gson.JsonElement?, code: Int, message: String) = JsonObject().apply {
        addProperty("jsonrpc", "2.0"); add("id", id); add("error", JsonObject().apply { addProperty("code", code); addProperty("message", message) }) }.toString()

    private fun respond(exchange: HttpExchange, status: Int, body: String, session: String? = null) {
        val bytes = body.toByteArray()
        session?.let { exchange.responseHeaders.add("Mcp-Session-Id", it) }
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1L else bytes.size.toLong())
        exchange.responseBody.use { if (bytes.isNotEmpty()) it.write(bytes) }
    }

    override fun close() { server.stop(0) }
    private companion object { const val SESSION = "loop-fake-session" }
}
