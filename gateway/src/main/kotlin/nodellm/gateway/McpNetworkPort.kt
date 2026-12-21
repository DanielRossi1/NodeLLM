package nodellm.gateway

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.cert.X509Certificate
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * The platform socket operations that MCP over TLS needs. Gateway code decides what is trusted, which deadlines apply and
 * what the owner is told; an adapter only performs the calls. The phone and the host share one java.net adapter
 * (nodellm.android.JavaMcpNetwork). [UNCONFIGURED] refuses every call, so a node that wires no adapter cannot reach an MCP server.
 */
interface McpNetworkPort : NetworkFailureClassifier {
    /**
     * Name lookup with no deadline of its own; callers bound it. Returns the address literals in the platform's preference order,
     * at most [MAXIMUM_ADDRESSES], so a dual-stack or multi-address host can be tried address by address; throws when the name does not resolve.
     */
    fun lookup(host: String): List<String>

    /** One TLS handshake to [address]:[port] within [timeoutMillis], sending no application data, then close. Returns the peer chain. */
    fun handshake(address: String, port: Int, timeoutMillis: Int, factory: SSLSocketFactory, serverName: String): List<X509Certificate>

    /** A factory whose sockets get [setup] applied before their handshake, on top of [delegate]'s sockets. */
    fun tlsSocketFactory(delegate: SSLSocketFactory, setup: (SSLSocket) -> Unit): SSLSocketFactory

    /** A trust manager that accepts a chain when any of [managers] does, with host name checks where the platform can make them. */
    fun combinedTrust(managers: List<X509TrustManager>): X509TrustManager

    /** True when the platform would send a request to [url] through a proxy; a proxy resolves the target itself. */
    fun usesProxy(url: String): Boolean

    /** [host] as ASCII (an IDN host as punycode). Throws [IOException] when it cannot be encoded. */
    fun asciiHost(host: String): String

    /**
     * A TCP connection to the address literal [address] (so no second name lookup), with [readTimeoutMillis] as the read deadline.
     * With [tls] the socket is layered over a TLS socket made by its factory for its server name and the handshake is done before
     * returning. A failure closes everything opened so far.
     */
    fun connect(address: String, port: Int, connectTimeoutMillis: Int, readTimeoutMillis: Int, tls: McpTlsRequest?): McpSocket

    companion object {
        /** The most addresses a lookup returns: enough for both IP families, and few enough that the connect timeout is shared sensibly. */
        const val MAXIMUM_ADDRESSES = 4

        val UNCONFIGURED: McpNetworkPort = object : McpNetworkPort {
            private fun refuse(): Nothing = throw IOException("The MCP network adapter is not configured on this node.")
            override fun lookup(host: String): List<String> = refuse()
            override fun handshake(address: String, port: Int, timeoutMillis: Int, factory: SSLSocketFactory, serverName: String): List<X509Certificate> = refuse()
            override fun tlsSocketFactory(delegate: SSLSocketFactory, setup: (SSLSocket) -> Unit): SSLSocketFactory = refuse()
            override fun combinedTrust(managers: List<X509TrustManager>): X509TrustManager = refuse()
            override fun usesProxy(url: String): Boolean = false
            override fun asciiHost(host: String): String = refuse()
            override fun connect(address: String, port: Int, connectTimeoutMillis: Int, readTimeoutMillis: Int, tls: McpTlsRequest?): McpSocket = refuse()
            override fun classify(error: Throwable): NetworkFailureKind? = null
        }
    }
}

/** The TLS layer of an [McpNetworkPort.connect]: the factory that makes the socket and the name used for SNI and the certificate check. */
class McpTlsRequest(val factory: SSLSocketFactory, val serverName: String)

/** An open connection from [McpNetworkPort.connect]. Closing it closes the TLS layer and the socket under it. */
interface McpSocket : Closeable {
    /** Closing must also release a thread blocked in a write on [output]: the gateway aborts a stalled send this way, from another thread. */
    val input: InputStream
    val output: OutputStream
}

/** How a network failure is worded to the master, without the platform exception types. */
enum class NetworkFailureKind { UNRESOLVED_HOST, CONNECTION_REFUSED, TIMEOUT, SEND_TIMEOUT }

/** Names the failure kind of one exception (not its causes), or null when it is not a network failure the master is told about. */
fun interface NetworkFailureClassifier {
    fun classify(error: Throwable): NetworkFailureKind?

    companion object {
        val NONE = NetworkFailureClassifier { null }
    }
}
