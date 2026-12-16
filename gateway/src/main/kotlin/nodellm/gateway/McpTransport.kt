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

/** One outbound request. [body] is null when no body is sent. Timeouts are in milliseconds. */
class McpHttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val body: ByteArray?,
    val connectTimeoutMillis: Int,
    val readTimeoutMillis: Int,
)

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
