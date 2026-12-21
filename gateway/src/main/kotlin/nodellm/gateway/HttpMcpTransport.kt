package nodellm.gateway

import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * The HTTP adapter for [McpTransport], over HttpURLConnection. Redirects are never followed, so a 3xx reaches the
 * client as a status. Only the status line and headers are read here; the body stays raw for [McpBoundedInput].
 * [userCertificates] supplies the user's CAs for [TrustMode.USER_CA] servers; the phone passes the platform store.
 * Without a proxy the exchange runs on the addresses resolved once here, tried in order ([McpDirectHttp]); with one, HttpURLConnection carries it
 * and no name is looked up here.
 * [network] is the platform port for name lookup and TLS sockets; without it every MCP call is refused.
 */
class HttpMcpTransport(
    private val userCertificates: UserCertificateSource = UserCertificateSource.NONE,
    private val network: McpNetworkPort = McpNetworkPort.UNCONFIGURED,
) : McpTransport {
    override fun exchange(request: McpHttpRequest): McpHttpResponse {
        val url = URL(request.url)
        if (!network.usesProxy(request.url)) {
            // Only a direct connection resolves the name here; a proxy resolves the target itself, and may know names this phone cannot.
            val addresses = resolveWithinConnectTimeout(url.host.removePrefix("[").removeSuffix("]"), request.connectTimeoutMillis)
            val tlsFactory = if (url.protocol.equals("https", ignoreCase = true)) McpTlsConnection.socketFactory(request.tls, userCertificates, network) else null
            if (tlsFactory == null && request.tls.mode != TrustMode.SYSTEM) error("A certificate setting needs an https:// endpoint")
            val target = McpDirectHttp.Target(url.protocol.equals("https", ignoreCase = true), url.host, url.port, url.file)
            return McpDirectHttp.exchange(request, target, addresses, tlsFactory, network)
        }
        val connection = url.openConnection() as HttpURLConnection
        val unregister = request.abort?.onCancel { connection.disconnect() }
        try {
            connection.requestMethod = request.method
            connection.doOutput = request.body != null
            request.body?.let { connection.setFixedLengthStreamingMode(it.size) } // streamed, so the send below is the write that blocks and the one that is bounded
            connection.instanceFollowRedirects = false
            connection.connectTimeout = request.connectTimeoutMillis
            connection.readTimeout = request.readTimeoutMillis
            if (request.tls.mode != TrustMode.SYSTEM) {
                val https = connection as? HttpsURLConnection ?: error("A certificate setting needs an https:// endpoint")
                McpTlsConnection.configure(https, request.tls, userCertificates, network)
            }
            request.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            request.body?.let { bytes ->
                McpSendDeadline.guard(request.readTimeoutMillis.toLong(), abort = { connection.disconnect() }) { connection.outputStream.use { it.write(bytes) } }
            }
            val status = connection.responseCode
            val headers = connection.headerFields.mapNotNull { (name, values) -> name?.let { it.lowercase() to (values.lastOrNull() ?: "") } }.toMap()
            // Only a successful answer has a body worth reading; an error body is never read, so it cannot grow the reply.
            val body = if (status in 200..299) connection.inputStream else ByteArray(0).inputStream()
            return McpHttpResponse(status, headers, body) { unregister?.invoke(); connection.disconnect() }
        } catch (failure: Exception) {
            unregister?.invoke()
            connection.disconnect()
            throw if (request.abort?.isCancelled == true) McpCallCancelled().apply { initCause(failure) } else failure
        }
    }

    /**
     * HttpURLConnection's connect timeout does not cover name lookup, and the platform lookup has no deadline of its own. The
     * lookup is therefore bounded by the same connect timeout, and a stuck lookup fails with a message that names the host.
     */
    private fun resolveWithinConnectTimeout(host: String, connectTimeoutMillis: Int): List<String> {
        try {
            return BoundedHostResolver(connectTimeoutMillis.toLong()) { network.lookup(it) }.resolve(host)
        } catch (timeout: HostLookupTimeout) {
            val within = if (connectTimeoutMillis % 1000 == 0) "${connectTimeoutMillis / 1000} s" else "$connectTimeoutMillis ms"
            throw HostLookupTimeout("Could not resolve $host within $within.").apply { initCause(timeout) }
        }
    }
}
