package nodellm.gateway

/**
 * The Host values the HTTPS server answers to: the phone's own addresses and loopback, each with the listening port.
 * Interface enumeration is slow, so the address set is reused for [ttlMillis]; but a Host that is not in it is checked
 * against a fresh enumeration (at most once per [minimumRefreshMillis]), so the first request after the phone moved to
 * another Wi-Fi network is not refused as HOST_REJECTED while the cache still holds the old addresses. The check is
 * case-insensitive, as host names are.
 */
class AllowedHosts(private val port: () -> Int, private val addresses: () -> List<String>, private val ttlMillis: Long = 5_000,
                   private val minimumRefreshMillis: Long = 1_000, private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
                   private val onAddressesChanged: (List<String>) -> Unit = {}) {
    private var allowed: Set<String> = emptySet()
    private var loadedAt = 0L
    private var loaded = false

    @Synchronized fun allows(host: String?): Boolean {
        if (host == null) return false
        val name = host.lowercase()
        val now = clock()
        if (!loaded || now - loadedAt !in 0 until ttlMillis) refresh(now)
        if (name in allowed) return true
        // An unknown Host may belong to an address that appeared after the last enumeration; looking is rate limited.
        if (now - loadedAt !in 0 until minimumRefreshMillis) refresh(now)
        return name in allowed
    }

    private fun refresh(now: Long) {
        val current = try { addresses() } catch (_: Exception) { null }
        // A failed enumeration keeps what was known, and loopback stays reachable either way.
        val names = (current ?: emptyList()).map { it.lowercase() }.toSet()
        // A local address that was not there at the last enumeration: the node's certificate may need to name it. Must return quickly.
        if (current != null && loaded && !names.all { "$it:${port()}" in allowed }) onAddressesChanged(current)
        allowed = (names + LOOPBACK).map { "$it:${port()}" }.toSet().let { fresh -> if (current == null) allowed + fresh else fresh }
        loadedAt = now; loaded = true
    }

    private companion object { val LOOPBACK = setOf("127.0.0.1", "localhost") }
}
