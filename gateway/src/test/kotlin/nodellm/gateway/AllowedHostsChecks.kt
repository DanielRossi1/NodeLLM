package nodellm.gateway

/** Host allow-list: follows a network change without a refusal window, is case-insensitive and survives a failed enumeration. */
fun main() {
    var now = 0L; var addresses = listOf("192.0.2.20"); var calls = 0; var failing = false
    val hosts = AllowedHosts({ 8080 }, { calls++; if (failing) throw java.net.SocketException("netlink") else addresses }, ttlMillis = 5_000, minimumRefreshMillis = 1_000, clock = { now })
    check(hosts.allows("192.0.2.20:8080") && hosts.allows("127.0.0.1:8080") && hosts.allows("localhost:8080"))
    check(!hosts.allows("192.0.2.20:9090") && !hosts.allows("evil.example:8080") && !hosts.allows(null))
    check(hosts.allows("LocalHost:8080"))

    // The phone joined another network 2 s ago: the first request with the new address is accepted at once.
    now = 2_000; addresses = listOf("198.51.100.7")
    check(hosts.allows("198.51.100.7:8080")) { "new address refused while the cache was stale" }

    // Unknown hosts trigger at most one enumeration per second, so a flood of bad Host values costs little.
    calls = 0; now = 2_500
    repeat(200) { check(!hosts.allows("attacker$it.example:8080")) }
    check(calls == 0) { "enumerated $calls times inside the refresh interval" }
    now = 4_000; check(!hosts.allows("other.example:8080")); check(calls == 1) { "calls $calls" }

    // An enumeration that fails keeps the known addresses and loopback.
    now = 20_000; failing = true
    check(hosts.allows("198.51.100.7:8080") && hosts.allows("127.0.0.1:8080"))
    println("Allowed hosts checks passed: new address accepted at once, flood is rate limited, case-insensitive, failed enumeration tolerated")
}
