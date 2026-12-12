package nodellm.gateway

/** The wanted order wins over the platform list; weak suites are never selected; empty means platform defaults. */
fun main() {
    check(TlsParameters.protocols(arrayOf("TLSv1.2", "TLSv1.3", "TLSv1.1")).contentEquals(arrayOf("TLSv1.3", "TLSv1.2"))) { "TLS 1.3 preferred, 1.2 kept, older protocols dropped" }
    check(TlsParameters.protocols(arrayOf("TLSv1.2")).contentEquals(arrayOf("TLSv1.2"))) { "TLS 1.2-only platform still serves" }
    check(TlsParameters.protocols(arrayOf("TLSv1.1")).contentEquals(arrayOf("TLSv1.2"))) { "no secure protocol supported falls back to the legacy attempt" }
    check(TlsParameters.ciphers(arrayOf("TLS_RSA_WITH_AES_128_CBC_SHA", "TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA256")).isEmpty()) { "non-AEAD and non-forward-secret suites never selected" }
    val mixed = TlsParameters.ciphers(arrayOf("TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA256", "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384", "TLS_AES_256_GCM_SHA384"))
    check(mixed.contentEquals(arrayOf("TLS_AES_256_GCM_SHA384", "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384"))) { "cipher intersection preserves the wanted order" }
    println("TLS parameter checks passed: TLS 1.3 preferred with 1.2 fallback, AEAD forward-secret suites only")
}
