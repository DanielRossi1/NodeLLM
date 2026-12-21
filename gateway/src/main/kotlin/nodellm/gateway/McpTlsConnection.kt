package nodellm.gateway

import java.security.SecureRandom
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager

/**
 * Applies a server's [TlsTrust] to one HTTPS connection. SYSTEM leaves the connection as it is. PINNED trusts only the pinned
 * leaf and turns hostname checks off, because the pin identifies the certificate. USER_CA keeps hostname checks on.
 * Both non-system modes use TLS 1.3/1.2 and the app's cipher list, like the phone's own HTTPS server. The sockets come from
 * the [network] port, which applies the settings chosen here to each socket before its handshake.
 */
internal object McpTlsConnection {
    fun configure(connection: HttpsURLConnection, trust: TlsTrust, userCertificates: UserCertificateSource, network: McpNetworkPort) {
        if (trust.mode == TrustMode.SYSTEM) return
        connection.sslSocketFactory = socketFactory(trust, userCertificates, network)
        if (trust.mode == TrustMode.PINNED) connection.hostnameVerifier = HostnameVerifier { _, _ -> true }
    }

    /**
     * The socket factory for [trust], for a caller that opens its own connection. A socket it layers over a connected one by
     * `createSocket(socket, name, port, true)` sends [name] as SNI and checks the certificate against [name], never the address.
     * SYSTEM keeps the platform's defaults and only turns host name checks on.
     */
    fun socketFactory(trust: TlsTrust, userCertificates: UserCertificateSource, network: McpNetworkPort): SSLSocketFactory {
        if (trust.mode == TrustMode.SYSTEM) return network.tlsSocketFactory(SSLSocketFactory.getDefault() as SSLSocketFactory) { tls ->
            tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        }
        val key = ContextKey(trust, userCertificates, network)
        val now = System.nanoTime()
        synchronized(contexts) {
            contexts[key]?.takeIf { trust.mode != TrustMode.USER_CA || now - it.builtAt < userCertificateLifetimeNanos }?.let { return it.factory }
            // Building a context parses the certificates and loads the platform store, which is the cost this cache removes. A pin is part
            // of the key, so a new pin is a new entry; the user's CAs can change under the same key, so that entry expires.
            if (contexts.size >= MAXIMUM_CONTEXTS) contexts.clear()
            val managers: Array<TrustManager> = when (trust.mode) {
                TrustMode.PINNED -> arrayOf(PinnedTrustManager(trust.sha256 ?: error("A pinned server has no fingerprint")))
                else -> arrayOf(network.combinedTrust(UserCaTrust.managers(userCertificates.certificates())))
            }
            val context = SSLContext.getInstance("TLS").apply { init(null, managers, SecureRandom()) }
            val factory = network.tlsSocketFactory(context.socketFactory, socketSetup(hostnameChecked = trust.mode != TrustMode.PINNED))
            contexts[key] = CachedFactory(factory, now)
            return factory
        }
    }

    private class ContextKey(val trust: TlsTrust, val certificates: UserCertificateSource, val network: McpNetworkPort) {
        override fun equals(other: Any?) = other is ContextKey && trust == other.trust && certificates === other.certificates && network === other.network
        override fun hashCode() = 31 * (31 * trust.hashCode() + System.identityHashCode(certificates)) + System.identityHashCode(network)
    }
    private class CachedFactory(val factory: SSLSocketFactory, val builtAt: Long)
    private val contexts = HashMap<ContextKey, CachedFactory>()
    private const val MAXIMUM_CONTEXTS = 16

    /** How long a context built from the user's installed CAs is reused before the store is read again; a CA installed meanwhile counts after this. */
    internal var userCertificateLifetimeNanos = 60_000_000_000L

    /** Protocols, cipher suites and the endpoint identification algorithm, which is the only switch for JSSE hostname checks. */
    internal fun socketSetup(hostnameChecked: Boolean): (SSLSocket) -> Unit = { tls ->
        tls.enabledProtocols = TlsParameters.protocols(tls.supportedProtocols)
        TlsParameters.ciphers(tls.supportedCipherSuites).takeIf { it.isNotEmpty() }?.let { tls.enabledCipherSuites = it }
        tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = if (hostnameChecked) "HTTPS" else null }
    }
}
