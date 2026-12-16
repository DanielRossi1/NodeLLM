package nodellm.gateway

import java.net.HttpURLConnection
import java.net.URL

/**
 * The HTTP adapter for [McpTransport], over HttpURLConnection. Redirects are never followed, so a 3xx reaches the
 * client as a status. Only the status line and headers are read here; the body stays raw for [McpBoundedInput].
 */
internal object HttpMcpTransport : McpTransport {
    override fun exchange(request: McpHttpRequest): McpHttpResponse {
        val connection = URL(request.url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = request.method
            connection.doOutput = request.body != null
            connection.instanceFollowRedirects = false
            connection.connectTimeout = request.connectTimeoutMillis
            connection.readTimeout = request.readTimeoutMillis
            request.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            request.body?.let { bytes -> connection.outputStream.use { it.write(bytes) } }
            val status = connection.responseCode
            val headers = connection.headerFields.mapNotNull { (name, values) -> name?.let { it.lowercase() to (values.lastOrNull() ?: "") } }.toMap()
            // Only a successful answer has a body worth reading; an error body is never read, so it cannot grow the reply.
            val body = if (status in 200..299) connection.inputStream else ByteArray(0).inputStream()
            return McpHttpResponse(status, headers, body) { connection.disconnect() }
        } catch (failure: Exception) {
            connection.disconnect()
            throw failure
        }
    }
}
