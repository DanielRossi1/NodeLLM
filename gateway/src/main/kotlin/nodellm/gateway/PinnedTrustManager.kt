package nodellm.gateway

import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

/** SHA-256 of a certificate's DER encoding, as lower-case hex: the value stored in a pinned server record. */
object CertificateFingerprint {
    fun sha256(certificate: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
}

/**
 * Trust by pin: the server is accepted only when its leaf certificate has exactly the pinned SHA-256. The pin replaces the
 * chain and CA checks, but the certificate must still be inside its validity dates. Hostname checks are not made here:
 * the connection skips them for pinned servers (see [McpTlsConnection]). The comparison is constant-time.
 */
internal class PinnedTrustManager(private val pin: String, private val nowMillis: () -> Long = System::currentTimeMillis) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("The MCP server sent no certificate")
        if (!MessageDigest.isEqual(CertificateFingerprint.sha256(leaf).toByteArray(Charsets.US_ASCII), pin.toByteArray(Charsets.US_ASCII))) {
            throw CertificateException("The MCP server certificate is not the pinned certificate")
        }
        val now = nowMillis()
        if (now < leaf.notBefore.time || now > leaf.notAfter.time) throw CertificateException("The pinned MCP server certificate is outside its validity dates")
    }

    /** Clients never present certificates to an MCP server in this app. */
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException("Client certificates are not used")
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
