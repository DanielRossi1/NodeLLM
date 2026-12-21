package nodellm.gateway

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import javax.net.ssl.SSLSocketFactory

/**
 * One HTTP/1.1 exchange over a socket opened to an address that is already resolved. HttpURLConnection looks the host up again
 * on its own, with no deadline, so an MCP call could hang on a broken DNS long after the bounded lookup had succeeded. Here the
 * only name lookup is the caller's. The Host header and, for https, SNI and certificate checks use the original name, never the
 * address. One request per connection (`Connection: close`); redirects are not followed; an error body is never read.
 */
internal object McpDirectHttp {
    /** The parts of the endpoint URL that the request needs. [port] is -1 when the URL names none; [file] is the path and query. */
    class Target(val https: Boolean, val host: String, val port: Int, val file: String) {
        val defaultPort: Int get() = if (https) 443 else 80
    }

    private const val MAXIMUM_HEAD_BYTES = 64 * 1024

    /** A body up to this size is joined to the head and written in one call, so a small request leaves in one segment (and one TLS record). */
    private const val JOIN_BODY_BYTES = 64 * 1024

    fun exchange(request: McpHttpRequest, url: Target, addresses: List<String>, tlsFactory: SSLSocketFactory?, network: McpNetworkPort): McpHttpResponse {
        val port = if (url.port != -1) url.port else url.defaultPort
        val name = asciiHost(url.host, network)
        val head = requestHead(request, url, name, port) // validated before any connection is made
        val tls = if (url.https) McpTlsRequest(tlsFactory ?: throw IOException("An https endpoint needs a TLS socket factory"), name.removePrefix("[").removeSuffix("]")) else null
        if (request.abort?.isCancelled == true) throw McpCallCancelled()
        val socket = connectAny(network, addresses, port, request, tls)
        val unregister = request.abort?.onCancel { socket.close() }
        try {
            McpSendDeadline.guard(request.readTimeoutMillis.toLong(), abort = { socket.close() }) {
                socket.output.apply {
                    val body = request.body
                    if (body != null && body.size <= JOIN_BODY_BYTES) write(head + body) else { write(head); body?.let { write(it) } }
                    flush()
                }
            }
            val input = BufferedInputStream(socket.input)
            val headDeadline = System.nanoTime() + request.readTimeoutMillis * 1_000_000L
            var status: Int
            var headers: Map<String, String>
            val budget = Budget(MAXIMUM_HEAD_BYTES, headDeadline)
            do { status = readStatus(input, budget); headers = readHeaders(input, budget) } while (status in 100..199)
            val body: InputStream = if (status !in 200..299 || request.method == "HEAD" || status == 204 || status == 205) InputStream.nullInputStream()
            else McpBoundedInput(framed(input, headers), request.maximumBodyBytes)
            return McpHttpResponse(status, headers, body) { unregister?.invoke(); runCatching { socket.close() } }
        } catch (failure: Exception) {
            unregister?.invoke()
            runCatching { socket.close() }
            throw if (request.abort?.isCancelled == true) McpCallCancelled().apply { initCause(failure) } else failure
        }
    }

    /**
     * Connects to the first address that answers, in the order given, within one connect timeout for all of them: each attempt gets
     * half of what is left (the last one all of it), so an unreachable first address cannot use the whole budget. A TLS failure is
     * about the server, not the route, so it ends the search; every other failure moves on, and the last one is thrown.
     */
    private fun connectAny(network: McpNetworkPort, addresses: List<String>, port: Int, request: McpHttpRequest, tls: McpTlsRequest?): McpSocket {
        require(addresses.isNotEmpty()) { "No address to connect to" }
        val deadline = System.nanoTime() + request.connectTimeoutMillis * 1_000_000L
        var last: Exception? = null
        for ((index, address) in addresses.withIndex()) {
            val left = (deadline - System.nanoTime()) / 1_000_000L
            if (left <= 0) break
            val share = if (index == addresses.lastIndex) left else maxOf(left / 2, 1L)
            try {
                return network.connect(address, port, share.toInt(), request.readTimeoutMillis, tls)
            } catch (failure: Exception) {
                if (generateSequence<Throwable>(failure) { it.cause?.takeIf { cause -> cause !== it } }.any { it is javax.net.ssl.SSLException || it is java.security.cert.CertificateException }) throw failure
                last = failure
            }
        }
        throw last ?: java.net.SocketTimeoutException("Connect timed out")
    }

    /**
     * The body stream for the declared framing. A message with both Content-Length and Transfer-Encoding, a Transfer-Encoding
     * other than a final `chunked`, or a Content-Length that is not plain digits is refused: those are the smuggling shapes.
     * A Content-Encoding other than identity is refused too, because the caller would read compressed bytes as JSON.
     */
    private fun framed(input: InputStream, headers: Map<String, String>): InputStream {
        val encoding = headers["content-encoding"]?.trim()?.lowercase()
        if (encoding != null && encoding != "identity") throw IOException("The server compressed the reply ($encoding), which this client did not ask for")
        val transfer = headers["transfer-encoding"]?.trim()?.lowercase()
        val length = headers["content-length"]
        if (transfer != null && length != null) throw IOException("The reply has both Content-Length and Transfer-Encoding")
        if (transfer != null) {
            if (transfer != "chunked") throw IOException("Unsupported Transfer-Encoding: $transfer")
            return ChunkedInput(input)
        }
        if (length != null) {
            if (length.isEmpty() || !length.all { it in '0'..'9' }) throw IOException("Bad Content-Length")
            return LengthInput(input, length.toLongOrNull() ?: throw IOException("Bad Content-Length"))
        }
        return input
    }

    /** The host as ASCII (IDN hosts as punycode), keeping IPv6 brackets: it is what Host, SNI and the certificate check use. */
    private fun asciiHost(host: String, network: McpNetworkPort): String =
        if (host.all { it.code in 0x21..0x7E }) host else network.asciiHost(host)

    private val token = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")

    private fun requestHead(request: McpHttpRequest, url: Target, host: String, port: Int): ByteArray {
        require(token.matches(request.method)) { "Invalid method" }
        val target = (url.file.ifEmpty { "/" }).let { if (it.startsWith("/")) it else "/$it" }
        require(target.none { it.code <= 0x20 || it.code == 0x7F || it.code > 0xFF }) { "Invalid request target" }
        val hostHeader = if (url.port == -1 || url.port == url.defaultPort) host else "$host:$port"
        val head = StringBuilder("${request.method} $target HTTP/1.1\r\nHost: $hostHeader\r\nConnection: close\r\n")
        val names = HashSet<String>()
        request.headers.forEach { (name, value) ->
            val lower = name.lowercase()
            if (lower in managed) return@forEach
            require(token.matches(name) && value.none { it == '\r' || it == '\n' || it == '\u0000' }) { "Invalid header $name" }
            names += lower
            head.append(name).append(": ").append(value).append("\r\n")
        }
        if ("accept-encoding" !in names) head.append("Accept-Encoding: identity\r\n")
        if (request.body != null || request.method in bodyMethods) head.append("Content-Length: ${request.body?.size ?: 0}\r\n")
        return head.append("\r\n").toString().toByteArray(Charsets.ISO_8859_1)
    }

    private val managed = setOf("host", "connection", "content-length", "transfer-encoding")
    private val bodyMethods = setOf("POST", "PUT", "PATCH")

    /** Bytes still allowed for the lines being read, and the moment after which the head is too slow (slowloris). */
    private class Budget(var bytes: Int, val deadlineNanos: Long)

    private fun readLine(input: InputStream, budget: Budget): String {
        val line = ByteArrayOutputStream()
        while (true) {
            val next = input.read()
            if (next < 0) throw EOFException("The server closed the connection before answering")
            if (--budget.bytes < 0) throw IOException("The response header is too large")
            if (System.nanoTime() > budget.deadlineNanos) throw McpHeadTimeout("The response header arrived too slowly")
            if (next == '\n'.code) return line.toString(Charsets.ISO_8859_1).trimEnd('\r')
            line.write(next)
        }
    }

    private fun readStatus(input: InputStream, budget: Budget): Int {
        val line = readLine(input, budget)
        val parts = line.split(' ', limit = 3)
        if (parts.size < 2 || !(parts[0] == "HTTP/1.1" || parts[0] == "HTTP/1.0")) throw IOException("The server did not answer with HTTP")
        val status = parts[1].takeIf { it.length == 3 && it.all { c -> c in '0'..'9' } }?.toInt() ?: throw IOException("Bad HTTP status line")
        if (status == 101) throw IOException("The server tried to switch protocols")
        return status
    }

    private fun readHeaders(input: InputStream, budget: Budget): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLine(input, budget)
            if (line.isEmpty()) return headers
            val colon = line.indexOf(':')
            val name = line.substring(0, maxOf(colon, 0))
            if (colon <= 0 || !token.matches(name)) throw IOException("Malformed response header line")
            val key = name.lowercase()
            val value = line.substring(colon + 1).trim()
            val earlier = headers[key]
            // Two Content-Length values that differ are a smuggling shape; any other repeated header is joined as HTTP allows.
            headers[key] = when {
                earlier == null -> value
                key == "content-length" -> if (earlier == value) value else throw IOException("Conflicting Content-Length headers")
                else -> "$earlier, $value"
            }
        }
    }

    /** Exactly [remaining] bytes; a shorter body is an error, not a silent end. */
    private class LengthInput(private val source: InputStream, private var remaining: Long) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0) return -1
            val next = source.read()
            if (next < 0) throw EOFException("The response body ended early")
            remaining--
            return next
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining <= 0) return -1
            val count = source.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
            if (count < 0) throw EOFException("The response body ended early")
            remaining -= count
            return count
        }
    }

    /** Chunked transfer coding: chunk extensions and trailers are skipped. */
    private class ChunkedInput(private val source: InputStream) : InputStream() {
        private var remaining = 0L
        private var finished = false
        private var started = false

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (finished) return -1
            if (remaining == 0L) { nextChunk(); if (finished) return -1 }
            val count = source.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
            if (count < 0) throw EOFException("The response body ended early")
            remaining -= count
            return count
        }

        private fun nextChunk() {
            val budget = Budget(MAXIMUM_HEAD_BYTES, Long.MAX_VALUE)
            if (started && readLine(source, budget).isNotEmpty()) throw IOException("Bad chunk framing") // the CRLF that ends the previous chunk
            started = true
            val digits = readLine(source, budget).substringBefore(';').trim()
            val size = digits.takeIf { it.isNotEmpty() && it.length <= 15 && it.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' } }?.toLong(16)
                ?: throw IOException("Bad chunk size")
            if (size == 0L) {
                while (readLine(source, budget).isNotEmpty()) { /* trailers */ }
                finished = true
            } else remaining = size
        }
    }
}

/** The response head did not arrive within the read timeout. */
internal class McpHeadTimeout(message: String) : IOException(message)
