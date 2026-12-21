package nodellm.gateway

import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A server that stops reading must not pin a call: the send ends at the deadline, in both the direct and the proxy path. */
fun main() {
    fun network(proxy: Boolean) = object : McpNetworkPort by nodellm.android.JavaMcpNetwork {
        override fun lookup(host: String): List<String> = listOf("127.0.0.1")
        override fun usesProxy(url: String): Boolean = proxy
    }
    fun call(transport: HttpMcpTransport, url: String, bytes: Int, readTimeout: Int) =
        transport.exchange(McpHttpRequest("POST", url, emptyMap(), ByteArray(bytes), 2_000, readTimeout))

    fun assertStalls(label: String, run: () -> Unit) {
        val started = System.nanoTime()
        val failure = runCatching(run).exceptionOrNull()
        val elapsed = (System.nanoTime() - started) / 1_000_000
        check(failure is McpSendTimeout) { "$label: a stalled send must fail with McpSendTimeout, got $failure after $elapsed ms: ${failure?.stackTraceToString()?.take(900)}" }
        check(elapsed in 900..4_000) { "$label: the send must end near its 1 s deadline, took $elapsed ms" }
        val text = McpFailureText.describe(failure, TlsTrust.SYSTEM, nodellm.android.JavaMcpNetwork)
        check(text.startsWith("The server stopped accepting the request")) { "$label: actionable text, got: $text" }
    }

    // A fake socket whose write blocks until the socket is closed.
    val released = CountDownLatch(1)
    val blocking = object : McpNetworkPort by network(false) {
        override fun connect(address: String, port: Int, connectTimeoutMillis: Int, readTimeoutMillis: Int, tls: McpTlsRequest?): McpSocket =
            object : McpSocket {
                override val input: InputStream = InputStream.nullInputStream()
                override val output: OutputStream = object : OutputStream() {
                    override fun write(b: Int) = block()
                    override fun write(b: ByteArray, off: Int, len: Int) = block()
                    private fun block() { released.await(); throw IOException("Socket closed") }
                }
                override fun close() { released.countDown() }
            }
    }
    assertStalls("fake blocking socket") { call(HttpMcpTransport(network = blocking), "http://stalled.invalid:9/mcp", 10, 1_000) }

    // A real peer that accepts and never reads, with a body far larger than the socket buffers.
    ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { silent ->
        val held = ArrayList<java.net.Socket>()
        Thread { while (!silent.isClosed) runCatching { held += silent.accept() } }.apply { isDaemon = true }.start()
        val url = "http://127.0.0.1:${silent.localPort}/mcp"
        assertStalls("loopback peer, direct") { call(HttpMcpTransport(network = network(false)), url, 64 * 1024 * 1024, 1_000) }
        assertStalls("loopback peer, proxy path") { call(HttpMcpTransport(network = network(true)), url, 64 * 1024 * 1024, 1_000) }
        held.forEach { runCatching { it.close() } }
    }

    // Normal requests are unaffected, and a quick send leaves no deadline behind that could fire later.
    val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    server.createContext("/ok") { exchange ->
        val received = exchange.requestBody.readBytes().size
        exchange.sendResponseHeaders(200, 0); exchange.responseBody.use { it.write("got $received".toByteArray()) }
    }
    server.start()
    try {
        for (proxy in listOf(false, true)) {
            val transport = HttpMcpTransport(network = network(proxy))
            repeat(2) {
                call(transport, "http://127.0.0.1:${server.address.port}/ok", 2_000_000, 1_000).use { reply ->
                    check(reply.status == 200 && reply.body.readBytes().decodeToString() == "got 2000000") { "proxy=$proxy: a normal request with a large body succeeds" }
                }
            }
        }
        Thread.sleep(1_300)
        call(HttpMcpTransport(network = network(false)), "http://127.0.0.1:${server.address.port}/ok", 10, 1_000).use { check(it.status == 200) { "still healthy after the old deadlines lapsed" } }
    } finally {
        server.stop(0)
    }
    check(released.await(1, TimeUnit.SECONDS)) { "the stalled fake socket was closed by the watchdog" }
    println("MCP send deadline checks passed: stalled sends end at the deadline (fake socket, loopback direct, proxy path), normal requests unaffected")
}
