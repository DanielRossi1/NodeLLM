package nodellm.gateway

import nodellm.android.JavaMcpNetwork
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.file.Files
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * userCa trust on the host: the platform store plus an injected list of user CAs. Only the trust-manager composition is
 * checked here; the phone's AndroidCAStore reading is not testable on the host and is listed as unverified on device.
 */
fun main() {
    val dir = Files.createTempDirectory("mcp-user-ca").toFile()
    val userCa = TlsFixtures.certificate(dir, "lab-ca.example")
    val stranger = TlsFixtures.certificate(dir, "stranger.example")
    val nas = TlsFixtures.certificate(dir, "nas.example")
    val expired = TlsFixtures.certificate(dir, "old-ca.example", startDays = -400)

    fun managerFor(certificates: List<X509Certificate>): X509TrustManager =
        JavaMcpNetwork.combinedTrust(UserCaTrust.managers(certificates))
    fun accepts(manager: X509TrustManager, certificate: X509Certificate): Boolean =
        runCatching { manager.checkServerTrusted(arrayOf(certificate), "ECDHE_ECDSA") }.isSuccess

    // The installed CA is trusted as an anchor; certificates it did not install are not, whatever the platform store holds.
    val withUserCa = managerFor(listOf(userCa.certificate))
    check(accepts(withUserCa, userCa.certificate)) { "a certificate installed by the user is trusted" }
    check(!accepts(withUserCa, stranger.certificate)) { "a certificate the user did not install is still refused" }
    check(!accepts(withUserCa, expired.certificate)) { "an expired user CA is refused" }

    // Without user CAs the composition is the platform store alone, which refuses the same self-signed certificate.
    val platformOnly = managerFor(emptyList())
    check(!accepts(platformOnly, userCa.certificate)) { "no user CA installed: the self-signed certificate is refused" }

    // The composed manager reports the first refusal when no store accepts, and advertises the issuers of every store.
    val refusal = runCatching { withUserCa.checkServerTrusted(arrayOf(stranger.certificate), "ECDHE_ECDSA") }.exceptionOrNull()
    check(refusal is CertificateException) { "a refusal is a CertificateException" }
    check(withUserCa.acceptedIssuers.any { it == userCa.certificate }) { "the user CA is advertised as an accepted issuer" }

    // The source is the only way user CAs enter: NONE contributes nothing, and an injected source is read as given.
    check(UserCertificateSource.NONE.certificates().isEmpty()) { "the default source has no user CAs" }
    check(accepts(managerFor(UserCertificateSource { listOf(userCa.certificate) }.certificates()), userCa.certificate)) { "an injected source feeds the composition" }

    // Endpoint identity: a real handshake with the peer name the client asks for. The server certificate names only nas.example.
    FakeTlsMcpServer(nas).use { server ->
        val port = URI(server.url).port
        fun handshakes(managers: Array<TrustManager>, peerHost: String): Boolean = handshake(managers, port, peerHost)
        val userCaManagers = arrayOf<TrustManager>(managerFor(listOf(nas.certificate)))
        check(handshakes(userCaManagers, "nas.example")) { "a user CA with the right host name is accepted" }
        check(!handshakes(userCaManagers, "wrong.example")) { "a user CA certificate for the wrong host is refused" }
        val untrusted = arrayOf<TrustManager>(managerFor(listOf(stranger.certificate)))
        check(!handshakes(untrusted, "nas.example")) { "a certificate from a CA the user did not install is refused, even with the right host" }

        // A basic delegate (no endpoint overloads) cannot check the host name, so an HTTPS endpoint check fails closed,
        // even for the right host; the platform managers are extended and never take this path.
        val chainOnly = object : X509TrustManager {
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val basicDelegate = arrayOf<TrustManager>(JavaMcpNetwork.combinedTrust(listOf(chainOnly)))
        check(!handshakes(basicDelegate, "nas.example")) { "a basic delegate is refused when HTTPS endpoint identification is requested" }
        check(!handshakes(basicDelegate, "wrong.example")) { "a basic delegate is refused for the wrong host too" }
        // Without an endpoint (basic overload) there is nothing to identify: the chain alone decides.
        JavaMcpNetwork.combinedTrust(listOf(chainOnly)).checkServerTrusted(arrayOf(nas.certificate), "ECDHE_ECDSA")
        // A basic delegate in a composition with an extended platform store still lets that store decide, and it is refused for HTTPS.
        val mixed = arrayOf<TrustManager>(JavaMcpNetwork.combinedTrust(listOf(chainOnly) + managerFor(listOf(nas.certificate))))
        check(handshakes(mixed, "nas.example")) { "an extended manager in the composition still accepts the right host" }
        check(!handshakes(mixed, "wrong.example")) { "the composition refuses the wrong host" }
    }

    println("MCP userCa trust checks passed: user CAs trusted by the composition, unknown and expired certificates refused, endpoint identity kept on real handshakes; the phone store reading is not verified on host")
}

/** One TLS client handshake to 127.0.0.1:[port] that asks for [peerHost] as the endpoint, the way the MCP client does. */
private fun handshake(managers: Array<TrustManager>, port: Int, peerHost: String): Boolean {
    val context = SSLContext.getInstance("TLS").apply { init(null, managers, SecureRandom()) }
    return runCatching {
        Socket().use { raw ->
            raw.connect(InetSocketAddress("127.0.0.1", port), 5_000)
            (context.socketFactory.createSocket(raw, peerHost, port, true) as SSLSocket).use { tls ->
                tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                tls.startHandshake()
            }
        }
    }.isSuccess
}
