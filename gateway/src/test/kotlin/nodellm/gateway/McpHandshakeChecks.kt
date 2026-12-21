package nodellm.gateway

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress

/** Regression: a failed MCP initialize left the client without a session forever (the id counter advanced, so the handshake never ran
 *  again). The handshake now completes before it is marked done and a failure is retried by the next call. */
private class FakeMcpServer(val failInitialize: Int, val failInitialized: Int) {
    val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    var initializeCount = 0
    val initializeSessions = mutableListOf<String?>()
    var toolListCount = 0
    private var initializeFailures = 0
    private var initializedFailures = 0

    init {
        server.createContext("/mcp") { exchange ->
            val body = JsonParser.parseString(exchange.requestBody.readBytes().decodeToString()).asJsonObject
            val method = body.get("method").asString
            val reply: (Int, String?) -> Unit = { status, json ->
                exchange.responseHeaders.add("Content-Type", "application/json")
                if (json == null) exchange.sendResponseHeaders(status, -1) else {
                    val bytes = json.toByteArray()
                    exchange.sendResponseHeaders(status, bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) }
                }
            }
            when (method) {
                "initialize" -> {
                    initializeCount++; initializeSessions += exchange.requestHeaders.getFirst("Mcp-Session-Id")
                    if (initializeFailures++ < failInitialize) reply(500, null) else {
                        exchange.responseHeaders.add("Mcp-Session-Id", "session-$initializeCount")
                        reply(200, """{"jsonrpc":"2.0","id":${body.get("id").asInt},"result":{"protocolVersion":"2025-06-18"}}""")
                    }
                }
                "notifications/initialized" -> if (initializedFailures++ < failInitialized) reply(500, null) else reply(202, null)
                "tools/list" -> { toolListCount++; reply(200, """{"jsonrpc":"2.0","id":${body.get("id").asInt},"result":{"tools":[{"name":"echo"}]}}""") }
                else -> reply(400, null)
            }
        }
        server.start()
    }
    fun url() = "http://127.0.0.1:${server.address.port}/mcp"
    fun close() = server.stop(0)
}

private fun failedInitializeIsRetried() {
    val fake = FakeMcpServer(failInitialize = 1, failInitialized = 0)
    try {
        val client = McpClient(fake.url(), null, 2_000, HttpMcpTransport(network = nodellm.android.JavaMcpNetwork))
        check(runCatching { client.tools() }.isFailure) { "the first handshake fails" }
        check(client.tools().map { it.name } == listOf("echo")) { "the next call retries the handshake" }
        check(fake.initializeCount == 2 && fake.toolListCount == 1) { "initialize ${fake.initializeCount}, tools ${fake.toolListCount}" }
        client.tools()
        check(fake.initializeCount == 2) { "a completed handshake is not repeated" }
    } finally { fake.close() }
}

private fun failedNotificationDropsTheSession() {
    val fake = FakeMcpServer(failInitialize = 0, failInitialized = 1)
    try {
        val client = McpClient(fake.url(), null, 2_000, HttpMcpTransport(network = nodellm.android.JavaMcpNetwork))
        check(runCatching { client.tools() }.isFailure) { "notifications/initialized fails once" }
        check(client.tools().map { it.name } == listOf("echo")) { "retry succeeds" }
        // The session from the failed attempt was not kept: the retry starts without it.
        check(fake.initializeSessions.size == 2 && fake.initializeSessions[1] == null) { "retry sent ${fake.initializeSessions}" }
    } finally { fake.close() }
}

fun main() {
    failedInitializeIsRetried()
    failedNotificationDropsTheSession()
    println("MCP handshake checks passed: a failed initialize or initialized notification is retried, completed handshakes are not repeated, a failed attempt keeps no session")
}
