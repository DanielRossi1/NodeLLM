package nodellm.gateway

import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Source of the certificates the user installed on the device as trusted CAs. The phone implementation reads the platform
 * certificate store; hosts and tests inject their own list. Implementations return only certificates, never keys.
 */
fun interface UserCertificateSource {
    fun certificates(): List<X509Certificate>

    companion object {
        val NONE = UserCertificateSource { emptyList() }
    }
}

/**
 * Trust for [TrustMode.USER_CA]: the platform trust store plus the user's CAs, each checked with the normal chain and
 * hostname rules. The managers are combined by the platform adapter ([McpNetworkPort.combinedTrust]).
 */
internal object UserCaTrust {
    fun managers(userCertificates: List<X509Certificate>): List<X509TrustManager> {
        val stores = mutableListOf(platformManagers(null))
        if (userCertificates.isNotEmpty()) {
            val userStore = KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                userCertificates.forEachIndexed { index, certificate -> setCertificateEntry("user-ca-$index", certificate) }
            }
            stores += platformManagers(userStore)
        }
        return stores.flatten()
    }

    private fun platformManagers(store: KeyStore?): List<X509TrustManager> =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }.trustManagers.filterIsInstance<X509TrustManager>()
}

/**
 * The decisions of a combined trust manager, free of socket types so the platform adapter only forwards JSSE's calls. A chain is
 * accepted when any manager accepts it; the first refusal is reported when none does. A manager without endpoint overloads cannot
 * check the host name, so it is refused whenever the connection asks for HTTPS identification.
 */
internal object CombinedTrustPolicy {
    fun acceptAny(managers: List<X509TrustManager>, check: (X509TrustManager) -> Unit) {
        var failure: CertificateException? = null
        for (manager in managers) {
            try { check(manager); return } catch (refusal: CertificateException) { failure = failure ?: refusal }
        }
        throw failure ?: CertificateException("No trusted certificate store is available")
    }

    fun refuseUnidentifiable(identification: String?) {
        if (identification == "HTTPS") {
            throw CertificateException("The trust manager cannot check the server host name for an HTTPS endpoint, so the certificate is refused")
        }
    }
}
