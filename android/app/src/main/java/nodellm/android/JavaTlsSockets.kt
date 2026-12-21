package nodellm.android

import nodellm.gateway.CombinedTrustPolicy
import java.net.InetAddress
import java.net.Socket
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

/** Delegates socket creation and applies [setup] to each SSL socket before its handshake. */
internal class ConfiguredSocketFactory(private val delegate: SSLSocketFactory, private val setup: (SSLSocket) -> Unit) : SSLSocketFactory() {
    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    override fun createSocket(socket: Socket, host: String, port: Int, autoClose: Boolean): Socket =
        configure(delegate.createSocket(socket, host, port, autoClose))
    override fun createSocket(host: String, port: Int): Socket = configure(delegate.createSocket(host, port))
    override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket =
        configure(delegate.createSocket(host, port, local, localPort))
    override fun createSocket(host: InetAddress, port: Int): Socket = configure(delegate.createSocket(host, port))
    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket =
        configure(delegate.createSocket(host, port, local, localPort))

    private fun configure(socket: Socket): Socket = (socket as SSLSocket).also(setup)
}

/**
 * JSSE calls the endpoint-aware overloads, which carry the socket or engine. Each extended delegate gets them, so its own host
 * name check runs; a basic delegate is judged on the chain only after [CombinedTrustPolicy.refuseUnidentifiable] has passed.
 * The basic overloads have no endpoint to check. Decisions are in [CombinedTrustPolicy].
 */
internal class CombinedTrustManager(private val managers: List<X509TrustManager>) : X509ExtendedTrustManager() {
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        CombinedTrustPolicy.acceptAny(managers) { it.checkServerTrusted(chain, authType) }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {
        val identification = (socket as? SSLSocket)?.sslParameters?.endpointIdentificationAlgorithm
        CombinedTrustPolicy.acceptAny(managers) { manager ->
            if (manager is X509ExtendedTrustManager) manager.checkServerTrusted(chain, authType, socket)
            else { CombinedTrustPolicy.refuseUnidentifiable(identification); manager.checkServerTrusted(chain, authType) }
        }
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {
        val identification = engine?.sslParameters?.endpointIdentificationAlgorithm
        CombinedTrustPolicy.acceptAny(managers) { manager ->
            if (manager is X509ExtendedTrustManager) manager.checkServerTrusted(chain, authType, engine)
            else { CombinedTrustPolicy.refuseUnidentifiable(identification); manager.checkServerTrusted(chain, authType) }
        }
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException("Client certificates are not used")
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = throw CertificateException("Client certificates are not used")
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = throw CertificateException("Client certificates are not used")
    override fun getAcceptedIssuers(): Array<X509Certificate> = managers.flatMap { it.acceptedIssuers.toList() }.toTypedArray()
}
