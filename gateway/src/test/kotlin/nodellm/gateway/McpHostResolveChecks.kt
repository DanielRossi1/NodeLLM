package nodellm.gateway

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

/** A port whose only working call is the name lookup; the rest are refused, as an unconfigured node would refuse them. */
private fun lookupOnly(resolve: (String) -> List<String>): McpNetworkPort = object : McpNetworkPort by nodellm.android.JavaMcpNetwork {
    override fun lookup(host: String): List<String> = resolve(host)
}

/** The MCP transport bounds its host lookup by the connect timeout: a stuck resolver fails fast, a working one proceeds. */
fun main() {
    val release = CountDownLatch(1)
    val stuckLookups = CopyOnWriteArrayList<String>()
    val stuck = HttpMcpTransport(network = lookupOnly { host -> stuckLookups += host; release.await(); listOf("127.0.0.1") })
    val started = System.nanoTime()
    val failure = runCatching {
        stuck.exchange(McpHttpRequest("GET", "http://slow-resolver.example:8080/mcp", emptyMap(), null, connectTimeoutMillis = 500, readTimeoutMillis = 500))
    }.exceptionOrNull()
    val elapsedMillis = (System.nanoTime() - started) / 1_000_000
    release.countDown()
    check(failure is HostLookupTimeout) { "a stuck lookup fails with a timeout: $failure" }
    check(failure.message == "Could not resolve slow-resolver.example within 500 ms.") { "the message names the host and the bound: ${failure.message}" }
    check(elapsedMillis < 3_000) { "a stuck lookup fails within the bound, not after the DNS wait: ${elapsedMillis} ms" }
    check(stuckLookups == listOf("slow-resolver.example")) { "the lookup is attempted once, by host name: $stuckLookups" }

    val failing = HttpMcpTransport(network = lookupOnly { throw java.net.UnknownHostException("no such host") })
    val unknown = runCatching {
        failing.exchange(McpHttpRequest("GET", "http://missing.example/mcp", emptyMap(), null, connectTimeoutMillis = 500, readTimeoutMillis = 500))
    }.exceptionOrNull()
    check(unknown is java.net.UnknownHostException) { "a lookup that fails outright keeps its own error type: $unknown" }

    val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    server.createContext("/mcp") { exchange ->
        exchange.sendResponseHeaders(200, 2)
        exchange.responseBody.use { it.write("ok".toByteArray()) }
    }
    server.start()
    try {
        val working = mutableListOf<String>()
        val proceeds = HttpMcpTransport(network = lookupOnly { host -> working += host; listOf("127.0.0.1") })
        val reply = proceeds.exchange(McpHttpRequest("GET", "http://localhost:${server.address.port}/mcp", emptyMap(), null,
            connectTimeoutMillis = 2_000, readTimeoutMillis = 2_000))
        val status = reply.status
        reply.close()
        check(status == 200) { "a working resolver lets the request proceed: HTTP $status" }
        check(working == listOf("localhost")) { "the working lookup ran once, for the host name: $working" }
    } finally {
        server.stop(0)
    }
    println("MCP host resolve checks passed: a stuck lookup fails within the connect timeout with the host named; a working lookup proceeds")
}
