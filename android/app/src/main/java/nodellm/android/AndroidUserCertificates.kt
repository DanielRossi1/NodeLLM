package nodellm.android

import nodellm.gateway.UserCertificateSource
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Collections

/**
 * The CA certificates the user installed on this phone, read from the platform's AndroidCAStore. Android lists installed
 * user CAs under the "user:" alias prefix; system CAs are excluded here because the platform store already covers them.
 * Only certificates are read, never keys.
 */
object AndroidUserCertificates : UserCertificateSource {
    private const val PLATFORM_STORE = "AndroidCAStore"
    private const val USER_PREFIX = "user:"

    override fun certificates(): List<X509Certificate> {
        val store = KeyStore.getInstance(PLATFORM_STORE).apply { load(null, null) }
        return Collections.list(store.aliases()).filter { it.startsWith(USER_PREFIX) }.mapNotNull { store.getCertificate(it) as? X509Certificate }
    }
}
