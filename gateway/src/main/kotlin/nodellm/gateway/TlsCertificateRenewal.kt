package nodellm.gateway

/**
 * When the node's self-signed certificate is kept and when a new one is made. A new certificate means a new fingerprint
 * that every browser and pinned client must accept again, so it is made only when needed: a wanted address is missing,
 * or the certificate is about to expire. A renewal keeps the addresses the old certificate named (most recent first, up
 * to [MAXIMUM_NAMES]), so moving between networks the phone has been on before does not change the fingerprint each time.
 */
object TlsCertificateRenewal {
    const val RENEW_BEFORE_EXPIRY_MILLIS = 30L * 24 * 60 * 60 * 1000
    const val MAXIMUM_NAMES = 16

    fun reusable(existingNames: Collection<String>, notAfterMillis: Long, wanted: Collection<String>, nowMillis: Long): Boolean =
        wanted.all { it in existingNames } && notAfterMillis - nowMillis > RENEW_BEFORE_EXPIRY_MILLIS

    /** The address names of the new certificate: every wanted one first, then earlier ones that still fit. */
    fun namesForNew(existingNames: Collection<String>, wanted: Collection<String>): List<String> =
        (wanted + existingNames).distinct().take(maxOf(MAXIMUM_NAMES, wanted.distinct().size))
}
