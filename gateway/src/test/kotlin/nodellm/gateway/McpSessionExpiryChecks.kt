package nodellm.gateway

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress

/** Regression: HTTP 404 on a request carrying Mcp-Session-Id must restart the session once (spec 2025-06-18); close() deletes the session. */
private class ExpiringServer(val expireListings: Int) {
    val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val initializeSessions = mutableListOf<String?>()
    var deletes = mutableListOf<String?>()
    private var listings = 0
    init {
        server.createContext("/mcp") { exchange ->
            val session = exchange.requestHeaders.getFirst("Mcp-Session-Id")
            fun send(status: Int, json: String?) {
                exchange.responseHeaders.add("Content-Type", "application/json")
                val bytes = (json ?: "").toByteArray()
                exchange.sendResponseHeaders(status, if (json == null) -1 else bytes.size.toLong())
                if (json != null) exchange.responseBody.use { it.write(bytes) } else exchange.close()
            }
            if (exchange.requestMethod == "DELETE") { deletes += session; return@createContext send(200, null) }
            val body = JsonParser.parseString(exchange.requestBody.readBytes().decodeToString()).asJsonObject
            val id = body.get("id")?.asInt
            when (body.get("method").asString) {
                "initialize" -> {
                    initializeSessions += session
                    exchange.responseHeaders.add("Mcp-Session-Id", "s${initializeSessions.size}")
                    send(200, """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-06-18"}}""")
                }
                "notifications/initialized" -> send(202, null)
                else -> if (listings++ < expireListings) send(404, null) else send(200, """{"jsonrpc":"2.0","id":$id,"result":{"tools":[{"name":"echo"}]}}""")
            }
        }
        server.start()
    }
    fun url() = "http://127.0.0.1:${server.address.port}/mcp"
}

fun main() {
    val once = ExpiringServer(expireListings = 1)
    try {
        val client = McpClient(once.url(), null, 2_000, HttpMcpTransport(network = nodellm.android.JavaMcpNetwork))
        check(client.tools().map { it.name } == listOf("echo")) { "the listing is retried after the 404" }
        check(once.initializeSessions == listOf(null, null)) { "the new initialize carries no old session: ${once.initializeSessions}" }
        client.close()
        check(once.deletes == listOf("s2")) { "close deletes the live session: ${once.deletes}" }
        client.close(); check(once.deletes.size == 1) { "close is idempotent" }
    } finally { once.server.stop(0) }
    val always = ExpiringServer(expireListings = 99)
    try {
        val failure = runCatching { McpClient(always.url(), null, 2_000, HttpMcpTransport(network = nodellm.android.JavaMcpNetwork)).tools() }.exceptionOrNull()
        check(failure != null && failure.message.orEmpty().contains("expired")) { "a second 404 is reported, not retried forever: $failure" }
        check(always.initializeSessions.size == 2) { "exactly one retry: ${always.initializeSessions}" }
    } finally { always.server.stop(0) }
    println("MCP session expiry checks passed: 404 restarts the session once, a repeated 404 fails, close deletes the session")
}
