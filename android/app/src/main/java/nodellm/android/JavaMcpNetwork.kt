package nodellm.android

import nodellm.gateway.McpNetworkPort
import nodellm.gateway.McpSocket
import nodellm.gateway.McpTlsRequest
import nodellm.gateway.NetworkFailureKind
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.IDN
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * The java.net implementation of [McpNetworkPort]. It sits in the app package, which the Android build and the host JVM build
 * both compile (tools/host_android_sources.py), so the gateway never imports java.net for MCP TLS.
 */
object JavaMcpNetwork : McpNetworkPort {
    /** Every address of the host in the platform's order, without repeats, at most [McpNetworkPort.MAXIMUM_ADDRESSES]. */
    override fun lookup(host: String): List<String> =
        InetAddress.getAllByName(host).mapNotNull { it.hostAddress }.distinct().take(McpNetworkPort.MAXIMUM_ADDRESSES).ifEmpty { throw UnknownHostException("No address for $host") }

    /** The address is a literal from [lookup], so connecting to it performs no second name lookup. */
    override fun handshake(address: String, port: Int, timeoutMillis: Int, factory: SSLSocketFactory, serverName: String): List<X509Certificate> =
        Socket().use { raw ->
            raw.connect(InetSocketAddress(InetAddress.getByName(address), port), timeoutMillis)
            raw.soTimeout = timeoutMillis
            (factory.createSocket(raw, serverName, port, true) as SSLSocket).use { tls ->
                tls.startHandshake()
                tls.session.peerCertificates.map { it as X509Certificate }
            }
        }

    override fun tlsSocketFactory(delegate: SSLSocketFactory, setup: (SSLSocket) -> Unit): SSLSocketFactory = ConfiguredSocketFactory(delegate, setup)

    override fun combinedTrust(managers: List<X509TrustManager>): X509TrustManager = CombinedTrustManager(managers)

    override fun usesProxy(url: String): Boolean =
        runCatching { ProxySelector.getDefault()?.select(URL(url).toURI()).orEmpty().any { it.type() != Proxy.Type.DIRECT } }.getOrDefault(false)

    override fun asciiHost(host: String): String =
        runCatching { IDN.toASCII(host, IDN.ALLOW_UNASSIGNED) }.getOrElse { throw IOException("Invalid host name") }

    override fun connect(address: String, port: Int, connectTimeoutMillis: Int, readTimeoutMillis: Int, tls: McpTlsRequest?): McpSocket {
        val plain = Socket()
        var socket: Socket = plain
        try {
            plain.tcpNoDelay = true // one small request, one small answer: Nagle's delay would only add latency
            plain.connect(InetSocketAddress(InetAddress.getByName(address), port), connectTimeoutMillis)
            plain.soTimeout = readTimeoutMillis
            if (tls != null) {
                val layered = tls.factory.createSocket(plain, tls.serverName, port, true) as SSLSocket
                socket = layered
                layered.startHandshake()
            }
            return JavaSocket(socket, plain)
        } catch (failure: Exception) {
            runCatching { socket.close() }
            runCatching { plain.close() }
            throw failure
        }
    }

    override fun classify(error: Throwable): NetworkFailureKind? = when (error) {
        is UnknownHostException -> NetworkFailureKind.UNRESOLVED_HOST
        is ConnectException -> NetworkFailureKind.CONNECTION_REFUSED
        is SocketTimeoutException -> NetworkFailureKind.TIMEOUT
        else -> null
    }

    /** The streams are read when asked, so a TLS socket's are taken after its handshake. */
    private class JavaSocket(private val socket: Socket, private val underlying: Socket) : McpSocket {
        override val input: InputStream get() = socket.getInputStream()
        override val output: OutputStream get() = socket.getOutputStream()
        override fun close() {
            // The raw socket first: closing it frees a thread blocked in a write, which a TLS close could wait behind.
            runCatching { underlying.close() }
            runCatching { socket.close() }
        }
    }
}
