package nodellm.android

import java.io.IOException
import java.io.InputStream
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Total time budget for one request. Armed when the first byte of the request arrives (keep-alive idle time is not
 * counted), released when serve() returns. Checked before and after every read, so a blocking read cannot extend it.
 */
class RequestDeadline(private val millis: Long = ConnectionLimits.REQUEST_READ_MILLIS,
                      /** Monotonic milliseconds, so NTP or manual clock changes cannot reopen or cut a request's budget. */
                      private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var armedAt = NOT_ARMED

    fun arm() { if (armedAt == NOT_ARMED) armedAt = clock() }
    fun release() { armedAt = NOT_ARMED }
    fun check() {
        if (armedAt != NOT_ARMED && clock() - armedAt > millis) throw SocketTimeoutException("Request read deadline exceeded")
    }

    private companion object { const val NOT_ARMED = -1L }
}

/** Wraps the socket input so NanoHTTPD's reads obey [deadline]; I/O failures lose their message (no paths leak). */
class DeadlineInput(private val input: InputStream, val deadline: RequestDeadline = RequestDeadline()) : InputStream() {
    private val single = ByteArray(1) // One connection reads from one thread, so the buffer is reused.
    /** A byte read by [peerClosed] that belongs to the next request: it is served first. */
    private var pushedBack = -1
    override fun read(): Int = if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff
    /** The peer shut down its sending side (EOF): the request is complete, but the client may still read the answer. */
    var inputFinished = false; private set
    /**
     * True when the client is gone. Called from the request's own thread while it waits for a job (the request body was read
     * already); it reads at most one byte with a 1 ms timeout, and a byte that arrives (a pipelined request) is kept for the next read.
     * EOF is not "gone": a client that half-closes after its request (HTTP/1.0 style, `shutdownOutput`) still waits for the reply and
     * is indistinguishable from one that closed fully, so EOF only marks [inputFinished] and stops probing. The client counts as gone on a
     * socket error (reset, broken connection); a full close without reset is noticed when the reply is written. Unverified over TLS on the phone.
     */
    fun peerClosed(socket: Socket): Boolean {
        if (pushedBack >= 0 || inputFinished) return false
        val previous = try { socket.soTimeout } catch (_: IOException) { return true }
        try {
            socket.soTimeout = PROBE_MILLIS
            val value = input.read()
            if (value >= 0) pushedBack = value else inputFinished = true
            return false
        } catch (_: SocketTimeoutException) { return false }
        catch (_: IOException) { return true }
        finally { try { socket.soTimeout = previous } catch (_: IOException) { /* the socket is closing; nothing left to restore */ } }
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (pushedBack >= 0 && length > 0) { deadline.check(); buffer[offset] = pushedBack.toByte(); pushedBack = -1; deadline.arm(); return 1 }
        deadline.check()
        val count = try { input.read(buffer, offset, length) }
        catch (timeout: SocketTimeoutException) { throw timeout }
        catch (_: IOException) { throw IOException("Connection input failed") }
        if (count > 0) deadline.arm()
        deadline.check()
        return count
    }
    override fun available(): Int = if (pushedBack >= 0) 1 else input.available()
    override fun close() = input.close()
    private companion object { const val PROBE_MILLIS = 1 }
}
