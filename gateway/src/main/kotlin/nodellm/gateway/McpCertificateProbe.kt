package nodellm.gateway

import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.time.Instant
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/** The facts the owner confirms before pinning a certificate. The probe itself saves and enables nothing. */
data class ProbedCertificate(val sha256: String, val subject: String, val issuer: String, val notBefore: Instant, val notAfter: Instant, val selfSigned: Boolean) {
    fun view(): Map<String, Any> = mapOf("sha256" to sha256, "subject" to subject, "issuer" to issuer,
        "notBefore" to notBefore.toString(), "notAfter" to notAfter.toString(), "selfSigned" to selfSigned)
}

/** The host and port of an https endpoint as the owner entered it. Port -1 means the default 443. */
data class ProbeEndpoint(val host: String, val port: Int)

/** Learns the leaf certificate an https endpoint presents. Implementations send no application data. */
fun interface CertificateProbe {
    fun probe(endpoint: ProbeEndpoint): ProbedCertificate
}

/**
 * Real probe: one TLS handshake through the [network] port, then close. The handshake accepts any chain on purpose, because the
 * owner is the one who decides whether the certificate is trusted; no request line, header or cookie is ever written.
 */
class SocketCertificateProbe(private val network: McpNetworkPort = McpNetworkPort.UNCONFIGURED, private val timeoutMillis: Int = 5_000,
                             private val resolver: HostResolver = BoundedHostResolver(timeoutMillis.toLong()) { network.lookup(it) }) : CertificateProbe {
    override fun probe(endpoint: ProbeEndpoint): ProbedCertificate {
        val host = endpoint.host.removePrefix("[").removeSuffix("]")
        val port = if (endpoint.port == -1) 443 else endpoint.port
        // Calls to the server go through the system proxy when there is one; this handshake would not, so what it learned could be another host's.
        if (network.usesProxy("https://${endpoint.host}:$port/")) throw McpSafeFailure("Certificate check can't go through a proxy. Pin the certificate from a network without one, or use a different trust setting.")
        // SNI carries the ASCII form of the name, as a real call does; an IDN host is sent as punycode.
        val serverName = if (host.all { it.code in 0x21..0x7E }) host else network.asciiHost(host)
        // The name lookup is bounded too: an unbounded lookup would hold the admin request for as long as DNS takes.
        val addresses = resolver.resolve(serverName)
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(ProbeOnlyTrust), SecureRandom()) }
        // The same protocols and ciphers as a real call (so a server that refuses them fails here too), and no host name check: the pin identifies the certificate.
        val factory = network.tlsSocketFactory(context.socketFactory, McpTlsConnection.socketSetup(hostnameChecked = false))
        var failure: Exception? = null
        for (address in addresses) {
            try {
                val leaf = network.handshake(address, port, timeoutMillis, factory, serverName).first()
                return ProbedCertificate(
                    sha256 = CertificateFingerprint.sha256(leaf), subject = leaf.subjectX500Principal.name, issuer = leaf.issuerX500Principal.name,
                    notBefore = leaf.notBefore.toInstant(), notAfter = leaf.notAfter.toInstant(), selfSigned = isSelfSigned(leaf))
            } catch (error: javax.net.ssl.SSLException) { throw error } catch (error: Exception) { failure = error }
        }
        throw failure ?: java.io.IOException("No address for the host")
    }

    private fun isSelfSigned(certificate: X509Certificate): Boolean =
        certificate.subjectX500Principal == certificate.issuerX500Principal && runCatching { certificate.verify(certificate.publicKey) }.isSuccess
}

/** Accepts any certificate, for the probe's single handshake only. It is never used for a request. */
private object ProbeOnlyTrust : X509TrustManager {
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
