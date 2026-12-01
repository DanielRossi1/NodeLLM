import nodellm.android.AndroidServer
import nodellm.android.ConnectionLimits
import nodellm.android.NodeRuntime

/** Regression (S2 F3): the read budget covers reading the request only. A reply streamed for longer than the budget completes. */
fun streamBudgetChecks() {
    val server = AndroidServer(NodeRuntime())
    try {
        server.readBudgetMillis = 1_000
        server.start(ConnectionLimits.IDLE_READ_MILLIS, false)
        val port = server.listeningPort
        val started = System.currentTimeMillis()
        val reply = exchange(port, "POST /api/jobs HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nAuthorization: Bearer ok\r\n" +
            "Content-Length: 6\r\nConnection: close\r\n\r\nstream")
        val elapsed = System.currentTimeMillis() - started
        check(reply.startsWith("HTTP/1.1 200")) { "the streamed reply was refused: ${reply.take(40)}" }
        check(reply.contains("data: tick") && reply.contains("data: end")) { "the stream was cut before its end: ${reply.takeLast(60)}" }
        check(elapsed >= 3_000) { "the stream finished early: $elapsed ms" }
        println("Stream budget checks passed: 3 s stream completes with a 1 s read budget (${elapsed} ms)")
    } finally { server.stop() }
}
