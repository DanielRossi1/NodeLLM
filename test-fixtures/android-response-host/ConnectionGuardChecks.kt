import nodellm.android.*
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException

/** Read budget, per-address cap, real loopback drip, and per-request isolation of Throwable (audit S2 findings 3 and 9). */
fun connectionGuardChecks() {
    deadlineChecks()
    admissionChecks()
    socketChecks()
}

private fun deadlineChecks() {
    var now = 0L
    val deadline = RequestDeadline(10_000) { now }
    val drip = object : InputStream() {
        override fun read(): Int = error("single-byte path goes through the array read")
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            now += 4_000; buffer[offset] = 'G'.code.toByte(); return 1
        }
    }
    val input = DeadlineInput(drip, deadline)
    repeat(3) { check(input.read() == 'G'.code) { "a timely byte must be delivered" } }
    check(runCatching { input.read() }.exceptionOrNull() is SocketTimeoutException) { "a drip past 10 s must time out" }
    deadline.release()
    now += 60_000
    check(input.read() == 'G'.code) { "a released budget re-arms at the next request" }
    idleKeepAliveChecks()
}

/** Regression: the budget was armed before the blocking read, so keep-alive idle time consumed it. */
private fun idleKeepAliveChecks() {
    var now = 0L
    var reads = 0
    val deadline = RequestDeadline(10_000) { now }
    val source = object : InputStream() {
        override fun read(): Int = error("single-byte path goes through the array read")
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            now += if (reads++ == 0) 60_000 else 4_000
            buffer[offset] = 'G'.code.toByte(); return 1
        }
    }
    val input = DeadlineInput(source, deadline)
    check(input.read() == 'G'.code) { "60 s of idle before the first byte must not time out" }
    repeat(2) { check(input.read() == 'G'.code) { "the budget starts at the first byte" } }
    check(runCatching { input.read() }.exceptionOrNull() is SocketTimeoutException) { "a read after the budget must time out" }
}

private fun admissionChecks() {
    val admission = ConnectionAdmission()
    val address = InetAddress.getByName("192.0.2.7")
    repeat(ConnectionLimits.CONNECTIONS_PER_ADDRESS) { check(admission.tryAcquire(address)) }
    check(!admission.tryAcquire(address)) { "a socket beyond the per-address cap was admitted" }
    check(ConnectionLimits.CONNECTIONS_PER_ADDRESS + ConnectionLimits.RESERVED_WORKERS <= ConnectionLimits.WORKERS) { "one address can occupy every worker" }
    check(admission.tryAcquire(InetAddress.getByName("192.0.2.8"))) { "the cap is per address" }
    admission.release(address)
    // The other address still holds a reserved worker, so this address may not take it back.
    check(!admission.tryAcquire(address)) { "an address with sockets open must not use a reserved worker" }
    admission.release(InetAddress.getByName("192.0.2.8"))
    check(admission.tryAcquire(address)) { "a closed socket frees its slot" }
    reservedWorkerChecks()
}

/** Regression: RESERVED_WORKERS was never enforced; an address holding a worker may not take the reserved ones. */
private fun reservedWorkerChecks() {
    val admission = ConnectionAdmission()
    val first = InetAddress.getByName("192.0.2.20")
    val second = InetAddress.getByName("192.0.2.21")
    val third = InetAddress.getByName("192.0.2.22")
    val fourth = InetAddress.getByName("192.0.2.23")
    repeat(ConnectionLimits.ADDRESS_WORKERS) { check(admission.tryAcquire(first)) }
    check(!admission.tryAcquire(first)) { "one address took more workers than ADDRESS_WORKERS" }
    check(admission.tryAcquire(second)) { "a new address must reach the reserved workers" }
    check(!admission.tryAcquire(second)) { "an address holding a worker must not take a reserved one" }
    check(!admission.tryAcquire(third)) { "a new remote address must not take the worker reserved for loopback" }
    check(admission.tryAcquire(InetAddress.getByName("127.0.0.1"))) { "loopback takes the worker remote addresses cannot" }
    check(!admission.tryAcquire(fourth)) { "all workers are taken" }
    admission.release(first)
    check(!admission.tryAcquire(second)) { "freeing one shared worker does not open the reservation to a known address" }
    check(ConnectionLimits.ADDRESS_WORKERS + ConnectionLimits.RESERVED_WORKERS <= ConnectionLimits.WORKERS)
}

internal fun exchange(port: Int, request: String, local: String = "127.0.0.1"): String = Socket().use { socket ->
    socket.bind(java.net.InetSocketAddress(local, 0)); socket.soTimeout = 6_000
    socket.connect(java.net.InetSocketAddress("127.0.0.1", port))
    socket.getOutputStream().write(request.toByteArray()); socket.getOutputStream().flush()
    socket.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
}

/** True when the server closed the socket within [millis], while this client keeps trickling one byte per second. */
private fun closedWithin(socket: Socket, millis: Long): Boolean {
    socket.soTimeout = 1_000
    val until = System.currentTimeMillis() + millis
    while (System.currentTimeMillis() < until) {
        try {
            socket.getOutputStream().write('a'.code); socket.getOutputStream().flush()
            if (socket.getInputStream().read() == -1) return true
        } catch (_: SocketTimeoutException) {
        } catch (_: IOException) { return true }
        Thread.sleep(1_000)
    }
    return false
}

private fun socketChecks() {
    val server = nodellm.android.AndroidServer(nodellm.android.NodeRuntime())
    try {
        server.start(ConnectionLimits.IDLE_READ_MILLIS, false)
        val port = server.listeningPort
        val host = "Host: 127.0.0.1:$port\r\n"
        val drips = (1..ConnectionLimits.CONNECTIONS_PER_ADDRESS).map { _ ->
            Socket("127.0.0.1", port).also { it.getOutputStream().write("GET /x HTTP/1.1\r\n${host}X-a: ".toByteArray()) }
        }
        // The cap is per address: the pool keeps RESERVED_WORKERS workers for other addresses while these sockets hold theirs.
        val other = exchange(port, "POST /api/jobs HTTP/1.1\r\n${host}Authorization: Bearer ok\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}", local = "127.0.0.2")
        check(other.startsWith("HTTP/1.1 200")) { "another address was starved by one address's sockets: ${other.take(40)}" }
        val refused = Socket("127.0.0.1", port).apply { soTimeout = 3_000 }
        check(runCatching { refused.getInputStream().read() }.getOrDefault(-1) == -1) { "a socket beyond the per-address cap was kept open" }
        refused.close()
        drips.forEach { check(closedWithin(it, 15_000)) { "a slow header drip was not closed by the read budget" } }
        drips.forEach { it.close() }

        val ok = exchange(port, "POST /api/jobs HTTP/1.1\r\n${host}Authorization: Bearer ok\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}")
        check(ok.startsWith("HTTP/1.1 200")) { "a valid request after the drips must succeed: ${ok.take(40)}" }

        val failing = exchange(port, "POST /api/jobs HTTP/1.1\r\n${host}Authorization: Bearer ok\r\nContent-Length: 4\r\nConnection: close\r\n\r\nboom")
        check(failing.startsWith("HTTP/1.1 500")) { "a Throwable must become a 500: ${failing.take(40)}" }
        check(failing.contains("Internal server error.") && !failing.contains("/data") && !failing.contains("secret-path")) {
            "the 500 body leaked the exception message"
        }
        val after = exchange(port, "POST /api/jobs HTTP/1.1\r\n${host}Authorization: Bearer ok\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}")
        check(after.startsWith("HTTP/1.1 200")) { "the worker must survive a failed request" }
        val fatal = exchange(port, "POST /api/jobs HTTP/1.1\r\n${host}Authorization: Bearer ok\r\nContent-Length: 3\r\nConnection: close\r\n\r\noom")
        check(!fatal.startsWith("HTTP/1.1 500") && !fatal.contains("secret-path")) { "an OutOfMemoryError must close the connection without a 500" }
        val recovered = exchange(port, "POST /api/jobs HTTP/1.1\r\n${host}Authorization: Bearer ok\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}")
        check(recovered.startsWith("HTTP/1.1 200")) { "the server must keep serving after an OutOfMemoryError" }
        println("Connection guard checks passed: read budget from first byte, per-address cap, reserved workers, generic 500, worker survival, OOM closes")
    } finally { server.stop() }
}
