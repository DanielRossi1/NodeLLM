import nodellm.android.AndroidServer
import nodellm.android.ConnectionLimits
import nodellm.android.NodeRuntime
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Socket

/** Early replies to requests whose declared body the route did not read (audit 2026-12-13, F-02). */
fun unreadBodyChecks() {
    drainChecks()
    statusLineChecks()
}

/** Regression: the reply was sent with the declared body still on the input, and closing then resets the client. */
private fun drainChecks() {
    val server = AndroidServer(NodeRuntime())
    try {
        val host = "Host: 127.0.0.1:${server.listeningPort}\r\n"
        val declared = 70_000
        val body = "x".repeat(declared)
        val badKey = "POST /api/jobs HTTP/1.1\r\n${host}Content-Type: application/json\r\nContent-Length: $declared\r\n\r\n$body"
        val overLimit = "POST /api/jobs HTTP/1.1\r\n${host}Authorization: Bearer ok\r\nContent-Type: application/json\r\nContent-Length: $declared\r\n\r\n$body"
        for ((name, raw) in listOf("bad key" to badKey, "over limit" to overLimit)) {
            val left = connection(server, raw)["unread"] as Int
            check(left <= declared - ConnectionLimits.UNREAD_DRAIN_BYTES) {
                "$name: $left of $declared bytes were still unread at the reply; closing would reset the client"
            }
        }
    } finally { server.stop() }
}

/** Real loopback socket: the status line must reach the client when the body is sent in full. */
private fun statusLineChecks() {
    val server = AndroidServer(NodeRuntime())
    try {
        server.start(ConnectionLimits.IDLE_READ_MILLIS, false)
        val port = server.listeningPort
        val host = "Host: 127.0.0.1:$port\r\n"
        val body = "x".repeat(70_000)
        val badKey = received(port, "POST /api/jobs HTTP/1.1\r\n${host}Content-Type: application/json\r\nContent-Length: 70000\r\nConnection: close\r\n\r\n$body")
        check(badKey.startsWith("HTTP/1.1 401")) { "a 70,000-byte body with a bad key lost its 401: ${badKey.take(40)}" }
        val overLimit = received(port, "POST /api/jobs HTTP/1.1\r\n${host}Authorization: Bearer ok\r\nContent-Type: application/json\r\nContent-Length: 70000\r\nConnection: close\r\n\r\n$body")
        check(overLimit.startsWith("HTTP/1.1 413")) { "an over-limit body lost its 413: ${overLimit.take(40)}" }
        println("Unread body checks passed: 70,000-byte bodies leave at most 4,464 bytes unread at the reply; 401 and 413 reach the client")
    } finally { server.stop() }
}

/** Sends [request] and returns every byte the server sent before it closed; a reset keeps what arrived before it. */
private fun received(port: Int, request: String): String {
    val reply = ByteArrayOutputStream()
    Socket("127.0.0.1", port).use { socket ->
        socket.soTimeout = 6_000
        try { socket.getOutputStream().write(request.toByteArray()); socket.getOutputStream().flush() } catch (_: IOException) {}
        val buffer = ByteArray(4096)
        while (true) {
            val count = try { socket.getInputStream().read(buffer) } catch (_: IOException) { -1 }
            if (count < 0) break
            reply.write(buffer, 0, count)
        }
    }
    return reply.toString(Charsets.ISO_8859_1.name())
}
