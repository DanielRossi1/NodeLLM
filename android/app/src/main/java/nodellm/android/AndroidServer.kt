package nodellm.android

import fi.iki.elonen.NanoHTTPD
import nodellm.gateway.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Socket

/** The fingerprint belongs to this server's startup TLS context; observing it never creates an identity. */
class AndroidServer private constructor(private val node: NodeRuntime, private val gateway: Gateway,
                                       port: Int, certificateFingerprint: String?) : NanoHTTPD("0.0.0.0", port) {
    // Keep existing constructors for previously compiled instrumentation clients.
    constructor(node: NodeRuntime, gateway: Gateway = node.gateway, port: Int = node.serverPort) : this(node, gateway, port, null)
    constructor(node: NodeRuntime, certificateFingerprint: String) : this(node, node.gateway, node.serverPort, certificateFingerprint)
    /** The SHA-256 fingerprint of the certificate new connections are served; follows a renewal while the server runs. */
    @Volatile var certificateFingerprint: String? = certificateFingerprint
    /** Called, quickly, when a request finds a local address the node did not know a moment ago. */
    @Volatile var onLocalAddressesChanged: ((List<String>) -> Unit)? = null
    init { setAsyncRunner(ConnectionPool()) }
    /** Each request is isolated: any exception or error except a VM failure becomes a generic 500 and the worker survives. */
    override fun serve(session: IHTTPSession): Response {
        val response = try { answer(session) }
        catch (error: Throwable) {
            // Only a real VM failure (OutOfMemoryError, InternalError) may end the worker; ConnectionPool logs it once.
            if (error is VirtualMachineError && error !is StackOverflowError) throw error
            internalError()
        }
        if (ActiveConnection.finishRequest()) response.closeConnection(true)
        return response
    }
    private fun internalError() = reply(Reply.error(500, "INTERNAL_ERROR", "Internal server error.")).apply { closeConnection(true) }
    /** Read budget per request; it covers reads only, so a streamed response may run longer. Tests shorten it. */
    internal var readBudgetMillis = ConnectionLimits.REQUEST_READ_MILLIS
    override fun createClientHandler(socket: Socket, input: InputStream): NanoHTTPD.ClientHandler =
        SocketHandler(DeadlineInput(input, RequestDeadline(readBudgetMillis)), socket)

    /** Socket handler of this server: NanoHTTPD runs it on a pool thread, and it reports itself to [ActiveConnection]. */
    inner class SocketHandler(guard: DeadlineInput, socket: Socket) : NanoHTTPD.ClientHandler(guard, socket),
        TrackedConnection by ConnectionState(guard.deadline, socket.inetAddress, { !guard.peerClosed(socket) }) {
        override fun run() {
            ActiveConnection.enter(this)
            try { super.run() } finally { ActiveConnection.leave() }
        }
    }

    /** Interface enumeration is slow on Android and the set changes rarely: reuse it for a few seconds (see [AllowedHosts]). */
    private val allowedHosts = AllowedHosts({ listeningPort }, { node.addresses() }, onAddressesChanged = { onLocalAddressesChanged?.invoke(it) })
    private val staticAssets = AssetCache()

    private fun answer(session: IHTTPSession): Response {
        val host = session.headers["host"]
        if (!allowedHosts.allows(host)) return early(session, Reply.error(403, "HOST_REJECTED", "Host is not allowed."))
        val origin = session.headers["origin"]
        if (origin != null && origin != "https://$host")
            return early(session, Reply.error(403, "ORIGIN_REJECTED", "Origin is not allowed."))
        // Project history routes take query parameters (path, version); every other route keeps the path alone.
        val path = if (session.uri.startsWith("/api/projects/")) session.uri + (session.queryParameterString?.let { "?$it" } ?: "") else session.uri
        if (path.startsWith("/api/") || path.startsWith("/v1/") || path == "/mcp") {
            val credential = Gateway.credential(session.headers["authorization"], session.headers["x-api-key"])
            gateway.preflight(session.method.name, path, credential)?.let { return early(session, it) }
            val limit = RequestBodyLimits.maximumBytes(session.method.name, path, session.headers["content-type"])
            if ((session.headers["content-length"]?.toLongOrNull() ?: 0L) > limit) return early(session, RequestBodyLimits.tooLarge(limit))
            val body = try { body(session, limit) } catch (_: Exception) {
                return reply(Reply.error(400, "INVALID_BODY", "Invalid request body or size.")).apply { closeConnection(true) }
            }
            return reply(gateway.dispatch(session.method.name, path, credential, session.headers["content-type"], body, preflighted = true,
                connected = { ActiveConnection.clientConnected() }))
        }
        if (session.method != Method.GET) return early(session, missing)
        val file = WebAssets.files[path] ?: return early(session, missing)
        val bytes = staticAssets.read(file) { node.context.assets.open(file).use { it.readBytes() } }
        val response = newFixedLengthResponse(Response.Status.OK, WebAssets.type(file), bytes.inputStream(), bytes.size.toLong())
        WebAssets.headersFor(path).forEach { (key, value) -> response.addHeader(key, value) }
        return unread(session, response)
    }

    /** Reads exactly Content-Length bytes; the route's limit was checked before, so only malformed lengths fail here. */
    private fun body(session: IHTTPSession, limit: Int): ByteArray {
        require(session.headers["transfer-encoding"] == null)
        val length = session.headers["content-length"]?.toInt() ?: 0
        require(length in 0..limit)
        val output = ByteArrayOutputStream(length)
        val buffer = ByteArray(4096)
        var remaining = length
        while (remaining > 0) {
            val count = session.inputStream.read(buffer, 0, minOf(buffer.size, remaining))
            require(count > 0)
            output.write(buffer, 0, count); remaining -= count
        }
        return output.toByteArray()
    }
    /** SSE must reach clients without waiting for NanoHTTPD's buffered gzip deflater. */
    override fun useGzipWhenAccepted(response: Response): Boolean =
        !response.mimeType?.substringBefore(';')?.trim().equals("text/event-stream", ignoreCase = true) &&
            super.useGzipWhenAccepted(response)
    private val missing = Reply.error(404, "NOT_FOUND", "Resource unavailable.")
    private fun early(session: IHTTPSession, value: Reply) = unread(session, reply(value))
    /** Close any response whose declared body was not consumed, including successful static GETs. */
    private fun unread(session: IHTTPSession, response: Response) = response.apply {
        if (session.headers["transfer-encoding"] != null || session.headers["content-length"].let { it != null && it != "0" }) {
            drain(session); closeConnection(true)
        }
    }
    /**
     * Reads up to [ConnectionLimits.UNREAD_DRAIN_BYTES] of the declared body before the close, so the close does not reset
     * the client before it reads the status. The read runs under the request's deadline; a failed read just stops.
     */
    private fun drain(session: IHTTPSession) {
        var remaining = minOf(session.headers["content-length"]?.toLongOrNull() ?: 0L, ConnectionLimits.UNREAD_DRAIN_BYTES.toLong())
        val buffer = ByteArray(4096)
        try {
            while (remaining > 0) {
                val count = session.inputStream.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (count < 0) break
                remaining -= count
            }
        } catch (_: IOException) {}
    }
    private fun reply(value: Reply): Response {
        val status = StatusLine(value.status)
        val response = value.stream?.let { newChunkedResponse(status, "text/event-stream; charset=utf-8", it) }
            ?: value.bytes?.let { newFixedLengthResponse(status, value.headers["Content-Type"] ?: "application/octet-stream", java.io.ByteArrayInputStream(it), it.size.toLong()) }
            ?: newFixedLengthResponse(status, "application/json", value.body)
        WebAssets.securityHeaders.forEach { (key, header) -> response.addHeader(key, header) }
        value.headers.filterKeys { value.bytes == null || !it.equals("Content-Type", true) }.forEach { (key, header) -> response.addHeader(key, header) }
        return response
    }
}

/**
 * The exact status code the gateway chose, with its standard reason phrase. NanoHTTPD's own table lacks codes such as 502 and
 * 507, and `Status.lookup` would turn them into a generic 500 on the phone; a code outside 100..599 is a server fault.
 */
private class StatusLine(code: Int) : NanoHTTPD.Response.IStatus {
    private val code = if (code in 100..599) code else 500
    override fun getRequestStatus(): Int = code
    override fun getDescription(): String = "$code ${HttpReasons.phrase(code)}"
}
