package nodellm.gateway

import java.net.InetAddress
private val IPV4_LITERAL = Regex("[0-9.]+")

/**
 * Address rules for every request a browsed page makes, applied before the network layer resolves anything.
 * Same scope as web.fetch: public https on port 443, no credentials, no private, loopback or link-local destinations.
 * DNS answers are pinned and re-checked by [PublicHttps.get]; this check also refuses names that are local by convention
 * (the app's own https://nodellm.local included) and IP literals in reserved ranges.
 */
object BrowserEgress {
    private val localSuffixes = listOf(".local", ".localhost", ".internal", ".lan", ".home", ".home.arpa", ".corp", ".intranet")

    /** Throws [IllegalArgumentException] with an actionable message when [url] may not be requested. */
    fun check(url: String) {
        val uri = PublicHttps.validate(url)
        val host = uri.host.trim('[', ']').lowercase().trimEnd('.')
        require(host.contains('.') || host.contains(':')) { "Local network names are unavailable" }
        require(localSuffixes.none { host.endsWith(it) } && host != "localhost") { "Local network names are unavailable" }
        if (host.contains(':') || host.matches(IPV4_LITERAL))
            require(runCatching { PublicHttps.publicAddress(InetAddress.getByName(host)) }.getOrDefault(false)) { "Private or reserved network destinations are unavailable" }
    }
}
