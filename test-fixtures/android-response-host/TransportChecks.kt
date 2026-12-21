import com.google.gson.Gson
import fi.iki.elonen.NanoHTTPD
import nodellm.android.AndroidServer
import nodellm.android.NodeRuntime
import nodellm.gateway.Reply
import java.io.InputStream
import java.io.OutputStream
import java.io.ByteArrayOutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.zip.GZIPInputStream

class Producer : InputStream() {
    val waitingForEof = CountDownLatch(1)
    val allowEof = CountDownLatch(1)
    private val bytes = "data: first\n\n".toByteArray()
    private var offset = 0
    override fun read(): Int {
        val value = ByteArray(1)
        return if (read(value, 0, 1) < 0) -1 else value[0].toInt() and 255
    }
    override fun read(buffer: ByteArray, start: Int, length: Int): Int {
        if (length == 0) return 0
        if (offset < bytes.size) {
            val count = minOf(length, bytes.size - offset)
            bytes.copyInto(buffer, start, offset, offset + count); offset += count
            return count
        }
        waitingForEof.countDown()
        check(allowEof.await(5, TimeUnit.SECONDS)) { "Producer EOF deadline" }
        return -1
    }
    override fun close() { allowEof.countDown() }
}

fun gzipAllowed(server: AndroidServer, response: NanoHTTPD.Response): Boolean {
    var type: Class<*>? = server.javaClass
    while (type != null) {
        val method = type.declaredMethods.firstOrNull { it.name == "useGzipWhenAccepted" }
        if (method != null) { method.isAccessible = true; return method.invoke(server, response) as Boolean }
        type = type.superclass
    }
    error("Missing NanoHTTPD compression policy")
}

fun streamCase(acceptGzip: Boolean): Map<String, Any> {
    val producer = Producer()
    val server = AndroidServer(NodeRuntime())
    val input = PipedInputStream(65536)
    val output = PipedOutputStream(input)
    // Observe each wire write immediately. Flush only the pipe notification, never the gzip deflater.
    val wire = object : OutputStream() {
        override fun write(value: Int) { output.write(value); output.flush() }
        override fun write(bytes: ByteArray, offset: Int, length: Int) { output.write(bytes, offset, length); output.flush() }
        override fun flush() { output.flush() }
        override fun close() { output.close() }
    }
    val executor = Executors.newFixedThreadPool(2)
    try {
        val reply = AndroidServer::class.java.getDeclaredMethod("reply", Reply::class.java).also { it.isAccessible = true }
        val response = reply.invoke(server, Reply(200, "", producer)) as NanoHTTPD.Response
        response.setRequestMethod(NanoHTTPD.Method.GET)
        response.setKeepAlive(false)
        val gzip = acceptGzip && gzipAllowed(server, response)
        response.setGzipEncoding(gzip)
        val send = NanoHTTPD.Response::class.java.getDeclaredMethod("send", OutputStream::class.java).also { it.isAccessible = true }
        val writer = executor.submit { send.invoke(response, wire); wire.close() }
        val reader = executor.submit<String> {
            val headers = headers(input)
            check(headers["transfer-encoding"] == "chunked")
            check((headers["content-encoding"] == "gzip") == gzip)
            val chunks = Chunks(input)
            val decoded = if (gzip) GZIPInputStream(chunks) else chunks
            decoded.bufferedReader().readLine()
        }
        check(producer.waitingForEof.await(2, TimeUnit.SECONDS))
        val beforeEof = try { check(reader.get(400, TimeUnit.MILLISECONDS) == "data: first"); true }
                        catch (_: TimeoutException) { false }
        producer.allowEof.countDown()
        check(reader.get(2, TimeUnit.SECONDS) == "data: first")
        writer.get(2, TimeUnit.SECONDS)
        return mapOf("acceptGzip" to acceptGzip, "compressed" to gzip, "eventDecodedBeforeEof" to beforeEof)
    } finally {
        producer.close(); input.close(); output.close(); server.stop()
        executor.shutdownNow()
        check(executor.awaitTermination(2, TimeUnit.SECONDS)) { "Own executor leaked" }
    }
}

fun jsonControl(): Map<String, Any> {
    val server = AndroidServer(NodeRuntime())
    try {
        val reply = AndroidServer::class.java.getDeclaredMethod("reply", Reply::class.java).also { it.isAccessible = true }
        val body = "{\"ok\":true}"
        val response = reply.invoke(server, Reply(200, body)) as NanoHTTPD.Response
        response.setRequestMethod(NanoHTTPD.Method.GET); response.setKeepAlive(false)
        val compressed = gzipAllowed(server, response)
        response.setGzipEncoding(compressed)
        val wire = ByteArrayOutputStream()
        val send = NanoHTTPD.Response::class.java.getDeclaredMethod("send", OutputStream::class.java).also { it.isAccessible = true }
        send.invoke(response, wire)
        val input = wire.toByteArray().inputStream()
        val headers = headers(input)
        check(headers["content-encoding"] == "gzip" && compressed)
        val chunks = if (headers["transfer-encoding"] == "chunked") Chunks(input) else input
        check(GZIPInputStream(chunks).reader().readText() == body)
        return mapOf("compressed" to compressed, "roundTrip" to true)
    } finally { server.stop() }
}

/** The gateway's own status code reaches the wire, including codes NanoHTTPD's table lacks (502, 507). */
fun statusLines() {
    val server = AndroidServer(NodeRuntime())
    try {
        val reply = AndroidServer::class.java.getDeclaredMethod("reply", Reply::class.java).also { it.isAccessible = true }
        for ((code, line) in mapOf(502 to "HTTP/1.1 502 Bad Gateway", 507 to "HTTP/1.1 507 Insufficient Storage", 429 to "HTTP/1.1 429 Too Many Requests", 503 to "HTTP/1.1 503 Service Unavailable")) {
            val response = reply.invoke(server, Reply.error(code, "X", "x")) as NanoHTTPD.Response
            check(response.status.requestStatus == code) { "status $code became ${response.status.requestStatus}" }
            response.setRequestMethod(NanoHTTPD.Method.GET); response.setKeepAlive(false)
            val wire = ByteArrayOutputStream()
            NanoHTTPD.Response::class.java.getDeclaredMethod("send", OutputStream::class.java).also { it.isAccessible = true }.invoke(response, wire)
            check(String(wire.toByteArray()).startsWith(line)) { "status line for $code: ${String(wire.toByteArray()).lineSequence().first()}" }
        }
    } finally { server.stop() }
}

fun main() {
    statusLines()
    val cases = listOf(streamCase(true), streamCase(false))
    val server = AndroidServer(NodeRuntime())
    val policies = listOf("text/event-stream", "text/event-stream; charset=utf-8", " TEXT/EVENT-STREAM ; charset=utf-8",
        "text/event-streaming", "text/plain", "text/html", "application/json").associateWith { mime ->
        gzipAllowed(server, NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, mime, "test"))
    }
    server.stop()
    println(Gson().toJson(mapOf("streamCases" to cases, "policies" to policies, "jsonControl" to jsonControl(), "socketsOpened" to 0)))
    check(cases.all { it["compressed"] == false && it["eventDecodedBeforeEof"] == true }) { "SSE buffered until producer EOF" }
    check(policies.filterKeys { it.substringBefore(';').trim().equals("text/event-stream", true) }.values.all { !it })
    check(listOf("text/event-streaming", "text/plain", "text/html", "application/json").all { policies[it] == true })
    keepAliveChecks()
    connectionGuardChecks()
    unreadBodyChecks()
    admissionSourceChecks()
    streamBudgetChecks()
}
