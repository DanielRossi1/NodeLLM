package nodellm.gateway

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * The connection uses the address the bounded lookup returned and never resolves the host again: the host names below do not
 * exist for the system resolver (".invalid"), so any second lookup would fail. TLS still names the original host.
 */
fun main() {
    fun fakeNetwork(lookups: MutableList<String>) = object : McpNetworkPort by nodellm.android.JavaMcpNetwork {
        override fun lookup(host: String): List<String> { lookups += host; return listOf("127.0.0.1") }
    }
    fun get(transport: HttpMcpTransport, url: String, tls: TlsTrust = TlsTrust.SYSTEM, headers: Map<String, String> = emptyMap()) =
        transport.exchange(McpHttpRequest("POST", url, headers, "hello".toByteArray(), 2_000, 2_000, tls))

    // Plain HTTP: a fixed-length body and a chunked body, with the original Host header and caller headers sent.
    val seen = CopyOnWriteArrayList<String>()
    val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    server.createContext("/fixed") { exchange ->
        seen += "${exchange.requestHeaders.getFirst("Host")}|${exchange.requestHeaders.getFirst("Authorization")}|${exchange.requestBody.readBytes().decodeToString()}"
        exchange.sendResponseHeaders(200, 2); exchange.responseBody.use { it.write("ok".toByteArray()) }
    }
    server.createContext("/chunked") { exchange ->
        exchange.requestBody.readBytes()
        exchange.sendResponseHeaders(200, 0); exchange.responseBody.use { it.write("a-chunked-answer".toByteArray()) }
    }
    server.createContext("/denied") { exchange -> exchange.sendResponseHeaders(401, -1); exchange.close() }
    server.start()
    try {
        val lookups = CopyOnWriteArrayList<String>()
        val transport = HttpMcpTransport(network = fakeNetwork(lookups))
        val base = "http://never-resolvable.invalid:${server.address.port}"
        get(transport, "$base/fixed?x=1", headers = mapOf("Authorization" to "Bearer t")).use { reply ->
            check(reply.status == 200 && reply.body.readBytes().decodeToString() == "ok") { "a fixed-length answer arrives through the resolved address" }
        }
        check(seen.single() == "never-resolvable.invalid:${server.address.port}|Bearer t|hello") { "Host keeps the original name and the body and headers arrive: $seen" }
        get(transport, "$base/chunked").use { reply ->
            check(reply.body.readBytes().decodeToString() == "a-chunked-answer") { "a chunked answer is decoded" }
        }
        get(transport, "$base/denied").use { reply ->
            check(reply.status == 401 && reply.body.readBytes().isEmpty()) { "an error status is reported and its body is not read" }
        }
        check(lookups.all { it == "never-resolvable.invalid" } && lookups.size == 3) { "one bounded lookup per call, by name: $lookups" }
    } finally {
        server.stop(0)
    }

    // TLS: SNI and the certificate check use the name asked for, not 127.0.0.1.
    val dir = Files.createTempDirectory("mcp-direct").toFile()
    val nas = TlsFixtures.certificate(dir, "nas.example")
    FakeTlsMcpServer(nas).use { tls ->
        val port = URI(tls.url).port
        val ca = UserCertificateSource { listOf(nas.certificate) }
        val transport = HttpMcpTransport(ca, fakeNetwork(CopyOnWriteArrayList()))
        val userCa = TlsTrust(TrustMode.USER_CA)
        get(transport, "https://nas.example:$port/mcp", userCa).use { check(it.status == 200) { "the right name is accepted through the resolved address" } }
        val wrong = runCatching { get(transport, "https://wrong.example:$port/mcp", userCa) }.exceptionOrNull()
        check(wrong is javax.net.ssl.SSLException) { "a certificate for another name is refused: $wrong" }
        val pinned = TlsTrust(TrustMode.PINNED, nas.sha256)
        get(transport, "https://wrong.example:$port/mcp", pinned).use { check(it.status == 200) { "a pinned certificate is accepted whatever the name" } }
        val system = runCatching { get(transport, "https://nas.example:$port/mcp") }.exceptionOrNull()
        check(system is javax.net.ssl.SSLException) { "system trust refuses the self-signed certificate: $system" }
    }

    // Hostile or odd servers over a raw socket: framing, size, speed and request-shape holes.
    class Raw(val script: (java.net.Socket, String) -> Unit) : AutoCloseable {
        val socket = java.net.ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        val heads = CopyOnWriteArrayList<String>()
        init {
            Thread {
                while (!socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    Thread {
                        runCatching {
                            val input = client.getInputStream(); val head = StringBuilder()
                            while (!head.endsWith("\r\n\r\n")) { val b = input.read(); if (b < 0) break; head.append(b.toChar()) }
                            val text = head.toString(); heads += text
                            input.readNBytes(Regex("Content-Length: (\\d+)").find(text)?.groupValues?.get(1)?.toInt() ?: 0)
                            script(client, text)
                        }
                        runCatching { client.close() }
                    }.apply { isDaemon = true }.start()
                }
            }.apply { isDaemon = true }.start()
        }
        val url get() = "http://hostile.invalid:${socket.localPort}/mcp"
        override fun close() { socket.close() }
    }
    fun reply(vararg raw: String): (java.net.Socket, String) -> Unit = { s, _ -> s.getOutputStream().apply { write(raw.joinToString("").toByteArray(Charsets.ISO_8859_1)); flush() } }
    val rawTransport = HttpMcpTransport(network = fakeNetwork(CopyOnWriteArrayList()))
    fun body(server: Raw): String = rawTransport.exchange(McpHttpRequest("POST", server.url, emptyMap(), "x".toByteArray(), 2_000, 1_000)).use { it.body.readBytes().decodeToString() }
    fun refuses(label: String, vararg raw: String) = Raw(reply(*raw)).use { server ->
        val failure = runCatching { body(server) }.exceptionOrNull()
        check(failure is java.io.IOException) { "$label must be refused with an IOException, got ${failure ?: "a body"}" }
    }
    Raw(reply("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nContent-Length: 2\r\n\r\nok")).use { check(body(it) == "ok") { "identical duplicate Content-Length is harmless" } }
    refuses("Content-Length together with Transfer-Encoding", "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nok\r\n0\r\n\r\n")
    refuses("conflicting Content-Length values", "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nContent-Length: 9\r\n\r\nok")
    refuses("a negative Content-Length", "HTTP/1.1 200 OK\r\nContent-Length: -5\r\n\r\nok")
    refuses("a signed Content-Length", "HTTP/1.1 200 OK\r\nContent-Length: +2\r\n\r\nok")
    refuses("a truncated body", "HTTP/1.1 200 OK\r\nContent-Length: 9\r\n\r\nok")
    refuses("a negative chunk size", "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n-1\r\nok\r\n0\r\n\r\n")
    refuses("a signed chunk size", "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n+2\r\nok\r\n0\r\n\r\n")
    refuses("an overflowing chunk size", "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nffffffffffffffffff\r\nok\r\n0\r\n\r\n")
    refuses("garbage after chunk data", "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nokXX\r\n0\r\n\r\n")
    refuses("a non-chunked Transfer-Encoding", "HTTP/1.1 200 OK\r\nTransfer-Encoding: gzip, chunked\r\n\r\n2\r\nok\r\n0\r\n\r\n")
    refuses("a compressed reply", "HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nContent-Length: 2\r\n\r\nok")
    refuses("a protocol switch", "HTTP/1.1 101 Switching Protocols\r\nUpgrade: x\r\n\r\nok")
    refuses("a header line without a colon", "HTTP/1.1 200 OK\r\nbroken line\r\nContent-Length: 2\r\n\r\nok")
    refuses("an obsolete folded header", "HTTP/1.1 200 OK\r\nX-A: 1\r\n folded\r\nContent-Length: 2\r\n\r\nok")
    refuses("a status that is not three digits", "HTTP/1.1 2000 OK\r\nContent-Length: 2\r\n\r\nok")
    refuses("an oversized header block", "HTTP/1.1 200 OK\r\n" + "X-Pad: ${"a".repeat(1000)}\r\n".repeat(100) + "\r\nok")
    Raw(reply("HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n1;ext=1\r\na\r\n1\r\nb\r\n0\r\nX-Trailer: t\r\n\r\n")).use { check(body(it) == "ab") { "1xx, chunk extensions and trailers are handled" } }
    Raw(reply("HTTP/1.1 304 Not Modified\r\nContent-Length: 50\r\n\r\n")).use { server ->
        rawTransport.exchange(McpHttpRequest("POST", server.url, emptyMap(), null, 2_000, 1_000)).use { check(it.status == 304 && it.body.readBytes().isEmpty()) { "304 has no body" } }
    }
    // An endless close-delimited body cannot exhaust memory: the reader stops at the shared 1 MiB limit.
    Raw { s, _ ->
        s.getOutputStream().apply { write("HTTP/1.1 200 OK\r\n\r\n".toByteArray()); val chunk = ByteArray(65536) { 'a'.code.toByte() }; repeat(64) { write(chunk) }; flush() }
    }.use { server ->
        val failure = runCatching { body(server) }.exceptionOrNull()
        check(failure != null) { "an endless body is capped" }
    }
    // Server-sent events: the first event is readable while the server keeps the stream open, and closing does not wait for the end.
    Raw { s, _ ->
        s.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n\r\ndata: {\"id\":1}\n\n".toByteArray()); flush() }
        Thread.sleep(5_000)
    }.use { server ->
        val started = System.nanoTime()
        rawTransport.exchange(McpHttpRequest("POST", server.url, emptyMap(), "x".toByteArray(), 2_000, 4_000)).use { reply ->
            val line = reply.body.bufferedReader().readLine()
            check(line == "data: {\"id\":1}") { "the first SSE event arrives incrementally: $line" }
        }
        check((System.nanoTime() - started) / 1_000_000 < 3_000) { "an open event stream is closed without waiting for its end" }
    }
    // Slowloris on the head: a byte at a time, forever, must end within about the read timeout, not 64 KiB of timeouts.
    Raw { s, _ -> s.getOutputStream().apply { write("HTTP/1.1 200 OK\r\n".toByteArray()); flush(); repeat(100) { write('X'.code); flush(); Thread.sleep(100) } } }.use { server ->
        val started = System.nanoTime()
        val failure = runCatching { rawTransport.exchange(McpHttpRequest("POST", server.url, emptyMap(), "x".toByteArray(), 2_000, 1_000)) }.exceptionOrNull()
        check(failure != null && (System.nanoTime() - started) / 1_000_000 < 3_000) { "a dripping header block is cut off: $failure" }
    }
    // Request shape: Host with IDN, IPv6 literal and port; identity encoding; Content-Length on an empty POST; injection refused.
    Raw(reply("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")).use { server ->
        rawTransport.exchange(McpHttpRequest("POST", "http://b\u00fccher.example:${server.socket.localPort}/mcp", emptyMap(), null, 2_000, 1_000)).close()
        rawTransport.exchange(McpHttpRequest("POST", "http://[::1]:${server.socket.localPort}/mcp", emptyMap(), null, 2_000, 1_000)).close()
        val sent = server.heads.joinToString("\n")
        check(sent.contains("Host: xn--bcher-kva.example:") && sent.contains("Host: [::1]:${server.socket.localPort}\r\n")) { "Host is punycode and keeps IPv6 brackets: $sent" }
        check(sent.contains("Accept-Encoding: identity") && sent.contains("Content-Length: 0")) { "identity encoding and an explicit empty length: $sent" }
    }
    for ((name, value) in listOf("X-A" to "v\r\nInjected: 1", "X-A\r\nInjected" to "v", "X A" to "v")) {
        val before = rawTransport.runCatching { exchange(McpHttpRequest("POST", "http://never.invalid:9/mcp", mapOf(name to value), null, 500, 500)) }.exceptionOrNull()
        check(before is IllegalArgumentException) { "a header with control characters or a bad name is refused before connecting: $before" }
    }
    check(runCatching { rawTransport.exchange(McpHttpRequest("POST", "http://never.invalid:9/a b", emptyMap(), null, 500, 500)) }.exceptionOrNull() is IllegalArgumentException) { "a request target with a space is refused" }

    // Misuse: a certificate setting on a plain endpoint is refused before any connection.
    val refused = runCatching { get(HttpMcpTransport(network = fakeNetwork(CopyOnWriteArrayList())), "http://x.invalid/mcp", TlsTrust(TrustMode.USER_CA)) }.exceptionOrNull()
    check(refused != null) { "a certificate setting needs https" }

    println("MCP direct connect checks passed: no second lookup, original Host/SNI/certificate name, chunked and fixed bodies, TLS trust modes kept")
}
