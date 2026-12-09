package nodellm.android

import java.io.IOException
import java.io.InputStream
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
    override fun read(): Int = if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        deadline.check()
        val count = try { input.read(buffer, offset, length) }
        catch (timeout: SocketTimeoutException) { throw timeout }
        catch (_: IOException) { throw IOException("Connection input failed") }
        if (count > 0) deadline.arm()
        deadline.check()
        return count
    }
    override fun available(): Int = input.available()
    override fun close() = input.close()
}
