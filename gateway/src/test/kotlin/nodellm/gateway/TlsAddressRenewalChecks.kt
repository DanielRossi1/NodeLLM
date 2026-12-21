package nodellm.gateway

import java.util.concurrent.Executor

/** Renewal while running: the decision, the coalesced trigger and failure handling (the live swap is checked in tools/android_tls_checks.sh). */
fun main() {
    decisionChecks()
    allowedHostsChecks()
    println("TLS address renewal checks passed: decision, coalesced trigger, failed renewal keeps old, new address seen by AllowedHosts")
}

private class FakeIdentity(var names: List<String>, var notAfter: Long) : RenewableTlsIdentity {
    var renewals = mutableListOf<List<String>>(); var failNext = false
    override fun addressNames() = names
    override fun notAfterMillis() = notAfter
    override fun renew(addressNames: List<String>): String {
        if (failNext) { failNext = false; error("keystore write failed") }
        renewals += addressNames; names = addressNames; return "FP${renewals.size}"
    }
}

private fun decisionChecks() {
    val day = 24L * 60 * 60 * 1000; val now = 1_000_000_000_000L
    val identity = FakeIdentity(listOf("192.0.2.20", "127.0.0.1"), now + 300 * day)
    var addresses = listOf("192.0.2.20"); val fingerprints = mutableListOf<String>(); val failures = mutableListOf<Exception>()
    val queue = ArrayDeque<Runnable>()
    val executor = Executor { queue.add(it) }
    val renewal = TlsAddressRenewal(identity, { addresses }, executor, { now }, { fingerprints += it }, { failures += it })

    check(!renewal.check() && identity.renewals.isEmpty()) { "an address the certificate names changes nothing" }
    addresses = listOf("198.51.100.5", "192.0.2.20")
    check(renewal.check() && identity.renewals == listOf(listOf("198.51.100.5", "192.0.2.20", "127.0.0.1"))) { "a new address renews, keeping earlier names: ${identity.renewals}" }
    check(fingerprints == listOf("FP1")) { "the new fingerprint is reported" }
    check(!renewal.check()) { "once named, the address renews nothing again" }

    // A burst of requests costs one check, off the caller.
    addresses = listOf("203.0.113.9"); identity.renewals.clear()
    repeat(50) { renewal.requestCheck() }
    check(queue.size == 1 && identity.renewals.isEmpty()) { "requests are coalesced and not run on the caller" }
    queue.removeFirst().run()
    check(identity.renewals.size == 1 && identity.renewals[0].first() == "203.0.113.9") { "the queued check renewed" }
    renewal.requestCheck(); check(queue.size == 1) { "a later request queues again" }
    queue.removeFirst().run()

    // A failed renewal keeps the old identity and is reported; a later check can succeed.
    addresses = listOf("203.0.113.77"); identity.failNext = true; val before = identity.names
    check(!renewal.check() && identity.names == before && failures.size == 1) { "failure keeps the old names and is reported" }
    check(renewal.check() && "203.0.113.77" in identity.names) { "the next check retries" }

    // An unreadable interface list changes nothing; a certificate near its expiry is renewed even without a new address.
    var throwing = true
    val flaky = TlsAddressRenewal(FakeIdentity(listOf("127.0.0.1"), now + day), { if (throwing) throw java.net.SocketException("netlink") else emptyList() }, executor, { now })
    check(!flaky.check()) { "a failed enumeration renews nothing" }
    throwing = false
    check(flaky.check()) { "a certificate inside the renewal window is renewed" }
}

private fun allowedHostsChecks() {
    var now = 0L; var addresses = listOf("192.0.2.20"); val seen = mutableListOf<List<String>>()
    val hosts = AllowedHosts({ 8080 }, { addresses }, ttlMillis = 5_000, minimumRefreshMillis = 1_000, clock = { now }, onAddressesChanged = { seen += it })
    check(hosts.allows("192.0.2.20:8080") && seen.isEmpty()) { "the first enumeration is not a change" }
    now = 6_000; check(hosts.allows("192.0.2.20:8080") && seen.isEmpty()) { "an unchanged set is not a change" }
    now = 12_000; addresses = listOf("192.0.2.20", "198.51.100.7")
    check(hosts.allows("198.51.100.7:8080") && seen == listOf(addresses)) { "a new local address is reported once: $seen" }
    now = 12_500; check(!hosts.allows("evil.example:8080") && seen.size == 1) { "a refused host reports nothing new" }
    now = 20_000; addresses = listOf("192.0.2.20"); check(hosts.allows("192.0.2.20:8080") && seen.size == 1) { "a lost address is not a reason to renew" }
}
