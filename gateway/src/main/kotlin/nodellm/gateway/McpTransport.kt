package nodellm.gateway

import java.io.Closeable
import java.io.InputStream

/**
 * Port for the HTTP exchanges an MCP client makes. The client decides what to send and how to read the answer;
 * an adapter (see [HttpMcpTransport]) moves the bytes. Implementations must not follow redirects: a 3xx is returned as is.
 * Request headers may carry the bearer token, so neither side may log or echo them.
 */
interface McpTransport {
    /** One request/response exchange. Throws when the server cannot be reached or the exchange fails at the socket level. */
    fun exchange(request: McpHttpRequest): McpHttpResponse
}

/** One outbound request. [body] is null when no body is sent. Timeouts are in milliseconds. [tls] is the server's trust setting. */
class McpHttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val body: ByteArray?,
    val connectTimeoutMillis: Int,
    val readTimeoutMillis: Int,
    val tls: TlsTrust = TlsTrust.SYSTEM,
    /** The largest body the caller accepts; an adapter that reads the body itself enforces it with [McpBoundedInput]. */
    val maximumBodyBytes: Long = McpBoundedInput.TEXT_BYTES.toLong(),
    /** When set, cancelling it closes this exchange's connection from another thread; an adapter that cannot do so ignores it. */
    val abort: McpAbort? = null,
)

/**
 * Cancels the exchanges that registered with it, from any thread. A transport registers the closing of its connection with
 * [onCancel] once the connection exists; a cancel before that runs the handler at once.
 */
class McpAbort {
    private val handlers = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    @Volatile var isCancelled = false
        private set

    fun cancel() {
        if (isCancelled) return
        isCancelled = true
        handlers.forEach { runCatching(it) }
    }

    /** Runs [handler] on [cancel], or now when already cancelled. Returns the call that unregisters it, for a connection that ended first. */
    fun onCancel(handler: () -> Unit): () -> Unit {
        handlers += handler
        if (isCancelled) runCatching(handler)
        return { handlers -= handler }
    }
}

/**
 * Status, headers and an unread body. Header lookup ignores case. [body] is raw: the caller applies the reply size
 * and deadline limits (see [McpBoundedInput]), so the limits live in one place whatever the adapter. Closing releases the exchange.
 */
class McpHttpResponse(
    val status: Int,
    private val headers: Map<String, String>,
    val body: InputStream,
    private val onClose: () -> Unit = {},
) : Closeable {
    /** The value of a header, or null when absent. [name] is matched case-insensitively. */
    fun header(name: String): String? = headers[name.lowercase()]

    override fun close() {
        try { body.close() } finally { onClose() }
    }
}
