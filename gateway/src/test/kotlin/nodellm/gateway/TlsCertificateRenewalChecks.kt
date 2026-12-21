package nodellm.gateway

/** The node certificate is replaced only when needed, and a replacement keeps the addresses it already named. */
fun main() {
    val day = 24L * 60 * 60 * 1000; val now = 1_000_000_000_000L
    val known = listOf("192.0.2.20", "127.0.0.1")
    check(TlsCertificateRenewal.reusable(known, now + 300 * day, listOf("192.0.2.20", "127.0.0.1"), now))
    // A subset of the named addresses is fine: leaving a network does not replace the certificate.
    check(TlsCertificateRenewal.reusable(known, now + 300 * day, listOf("127.0.0.1"), now))
    // A new address, or an expiry inside the renewal window, replaces it.
    check(!TlsCertificateRenewal.reusable(known, now + 300 * day, listOf("198.51.100.5", "127.0.0.1"), now))
    check(!TlsCertificateRenewal.reusable(known, now + 29 * day, known, now))
    check(!TlsCertificateRenewal.reusable(known, now - day, known, now))
    check(TlsCertificateRenewal.reusable(known, now + 31 * day, known, now))

    // The renewal names the wanted addresses first and keeps the earlier ones, without duplicates and within the limit.
    val renewed = TlsCertificateRenewal.namesForNew(known, listOf("198.51.100.5", "127.0.0.1"))
    check(renewed == listOf("198.51.100.5", "127.0.0.1", "192.0.2.20")) { "names $renewed" }
    val many = (1..40).map { "198.51.100.$it" }
    check(TlsCertificateRenewal.namesForNew(many, listOf("192.0.2.99")).let { it.size == TlsCertificateRenewal.MAXIMUM_NAMES && it.first() == "192.0.2.99" })
    // The addresses wanted now are never dropped, even above the limit, so the new certificate is reusable at the next start.
    val wanted = (1..20).map { "203.0.113.$it" }
    check(TlsCertificateRenewal.reusable(TlsCertificateRenewal.namesForNew(emptyList(), wanted), now + 300 * day, wanted, now))
    println("TLS certificate renewal checks passed: reuse rules, renewal window, names kept across a renewal")
}
