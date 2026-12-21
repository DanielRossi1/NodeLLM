package nodellm.gateway

import nodellm.android.DeadlineInput
import nodellm.android.RequestDeadline
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

private fun pair(block: (client: Socket, server: Socket) -> Unit) {
    ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
        Socket(InetAddress.getLoopbackAddress(), listener.localPort).use { client ->
            listener.accept().use { server -> block(client, server) }
        }
    }
}

/**
 * Client presence: the probe is rate limited centrally, a half-closed client (EOF after its request) keeps its job, a reset connection
 * cancels it, the socket timeout is restored, and a pipelined byte read by the probe arms the request deadline. Plain sockets; TLS is device-unverified.
 */
fun main() {
    // Throttle: a route polling per token causes at most one transport probe per POLL_MILLIS; "gone" is final.
    run {
        var now = 0L; var probes = 0; var open = true
        ClientPresence.with({ probes++; open }, { now }) {
            repeat(1000) { check(ClientPresence.connected()) }
            check(probes == 1) { "1000 polls in the same instant probe once, was $probes" }
            now += ClientPresence.POLL_MILLIS - 1
            check(ClientPresence.connected() && probes == 1) { "still inside the interval" }
            now += 1
            check(ClientPresence.connected() && probes == 2) { "probes again after the interval" }
            open = false; now += ClientPresence.POLL_MILLIS
            check(!ClientPresence.connected() && probes == 3)
            check(!ClientPresence.connected() && probes == 3) { "gone is final and not probed again" }
        }
    }

    // Half-close: the client shut down its output after the request and still waits for the reply.
    pair { client, server ->
        val input = DeadlineInput(server.getInputStream(), RequestDeadline())
        server.soTimeout = 7_000
        client.getOutputStream().write("GET / HTTP/1.0\r\n\r\n".toByteArray()); client.shutdownOutput()
        val buffer = ByteArray(64); var total = 0
        while (total < 18) total += input.read(buffer, total, buffer.size - total)
        repeat(3) { check(!input.peerClosed(server)) { "EOF after half-close is not 'gone'" } }
        check(input.inputFinished) { "EOF is recorded as input finished" }
        check(server.soTimeout == 7_000) { "socket timeout restored: ${server.soTimeout}" }
        server.getOutputStream().write("reply".toByteArray()); server.getOutputStream().flush()
        check(String(client.getInputStream().readNBytes(5)) == "reply") { "the half-closed client still reads the answer" }
    }

    // A silent open connection is present, and its timeout survives the probe.
    pair { _, server ->
        val input = DeadlineInput(server.getInputStream(), RequestDeadline())
        server.soTimeout = 0
        check(!input.peerClosed(server) && server.soTimeout == 0 && !input.inputFinished)
    }

    // A reset connection is gone.
    pair { client, server ->
        val input = DeadlineInput(server.getInputStream(), RequestDeadline())
        client.setSoLinger(true, 0); client.close()
        waitFor("reset detected") { input.peerClosed(server) }
    }

    // A pipelined byte read by the probe is served first and starts the next request's deadline.
    pair { client, server ->
        var now = 0L
        val deadline = RequestDeadline(1_000) { now }
        val input = DeadlineInput(server.getInputStream(), deadline)
        client.getOutputStream().write('G'.code); client.getOutputStream().flush()
        waitFor("byte probed") { input.peerClosed(server); input.available() > 0 }
        check(input.read() == 'G'.code)
        now = 1_500
        check(runCatching { deadline.check() }.exceptionOrNull() is SocketTimeoutException) { "the pushed-back byte armed the deadline" }
    }
    println("Client presence checks passed: throttled probe, half-close keeps the job, reset cancels, timeout restored, pushed-back byte arms the deadline")
}
