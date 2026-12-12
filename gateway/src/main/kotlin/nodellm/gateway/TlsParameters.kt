package nodellm.gateway

/**
 * TLS hardening for the phone's HTTPS server: TLS 1.3 where the platform offers it, TLS 1.2 otherwise,
 * and only forward-secret AEAD cipher suites. Selection intersects the wanted lists with what the
 * platform reports as supported, so an older device keeps working with the strongest available subset;
 * an empty cipher intersection means "leave the platform defaults" instead of breaking the handshake.
 */
object TlsParameters {
    val PROTOCOLS = arrayOf("TLSv1.3", "TLSv1.2")
    val CIPHERS = arrayOf(
        "TLS_AES_128_GCM_SHA256", "TLS_AES_256_GCM_SHA384", "TLS_CHACHA20_POLY1305_SHA256",
        "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256", "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384",
        "TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256", "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256",
        "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384", "TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256",
    )

    fun protocols(supported: Array<String>): Array<String> {
        val selected = PROTOCOLS.filter { it in supported }
        return if (selected.isEmpty()) arrayOf("TLSv1.2") else selected.toTypedArray()
    }

    fun ciphers(supported: Array<String>): Array<String> = CIPHERS.filter { it in supported }.toTypedArray()
}
