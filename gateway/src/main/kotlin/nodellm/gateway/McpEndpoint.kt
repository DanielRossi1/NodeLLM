package nodellm.gateway

import java.net.URI

/**
 * Endpoint rules for master-configured MCP servers. Https is the default. Plain http is allowed only for loopback or
 * local-network hosts, and only when the server record carries the master's "Allow unencrypted connection" choice.
 */
object McpEndpoint {
    private val localNameSuffixes = listOf(".local", ".lan", ".home.arpa")

    private const val INVALID = "Use an http(s) MCP endpoint URL without credentials"

    /** Master-entered endpoint: http(s) only, no credentials in the URL, no fragments, never a link-local or unspecified address. */
    fun validated(value: String): URI {
        // A URI parse error echoes the whole input, which may carry a query secret: the refusal is the fixed message instead.
        val uri = runCatching { URI(value.trim()) }.getOrElse { throw IllegalArgumentException(INVALID) }
        require(uri.scheme in setOf("https", "http") && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.fragment == null) { INVALID }
        require(!isBlocked(uri)) { "This address cannot host an MCP server" }
        return uri
    }

    /** The transport the server record allows: plain http needs a loopback or local-network host and the acknowledgement; a token needs https or loopback. */
    fun requireTransport(endpoint: URI, allowUnencrypted: Boolean, hasToken: Boolean, tls: TlsTrust = TlsTrust.SYSTEM) {
        require(tls.mode == TrustMode.SYSTEM || endpoint.scheme == "https") { "A certificate trust setting applies only to https:// endpoints." }
        if (endpoint.scheme == "http") {
            require(isLoopback(endpoint) || isLocalNetwork(endpoint)) { "Plain http is allowed only for localhost or a local-network address. Use an https:// endpoint." }
            require(allowUnencrypted) { "This server uses plain http. Turn on 'Allow unencrypted connection' for this server, or use an https:// endpoint." }
        }
        if (hasToken) requireBearerTransport(endpoint)
    }

    /** A bearer token travels only over https, or to loopback for local tests: plain http would expose it. */
    fun requireBearerTransport(endpoint: URI) {
        require(endpoint.scheme == "https" || isLoopback(endpoint)) {
            "The MCP token is sent only over https. Use an https:// endpoint, or localhost for a local test server." }
    }

    fun isLoopback(endpoint: URI): Boolean {
        val host = hostOf(endpoint)
        return host == "localhost" || ipv4Of(host)?.get(0) == 127 || ipv6Of(host)?.let { words -> words.take(7).all { it == 0 } && words[7] == 1 } == true
    }

    /** RFC 1918 IPv4, IPv6 unique-local addresses, and names under .local, .lan or .home.arpa. Names are not resolved here. */
    fun isLocalNetwork(endpoint: URI): Boolean {
        val host = hostOf(endpoint)
        ipv4Of(host)?.let { octets ->
            return octets[0] == 10 || (octets[0] == 172 && octets[1] in 16..31) || (octets[0] == 192 && octets[1] == 168)
        }
        if (host.startsWith("[fc") || host.startsWith("[fd")) return true
        return localNameSuffixes.any { host.endsWith(it) }
    }

    /**
     * Link-local (169.254/16, fe80::/10) and unspecified (0.0.0.0/8, ::) addresses are never MCP servers, in any spelling of
     * the literal: IPv4-mapped IPv6 ([::ffff:169.254.169.254]) and expanded IPv6 included. Names are never resolved here.
     */
    fun isBlocked(endpoint: URI): Boolean {
        val host = hostOf(endpoint)
        ipv4Of(host)?.let { octets -> return octets[0] == 0 || (octets[0] == 169 && octets[1] == 254) }
        return ipv6Of(host)?.let { words -> words.all { it == 0 } || (words[0] and 0xFFC0) == 0xFE80 } == true
    }

    /** The IPv6 literal in brackets as eight 16-bit groups; null for anything else. */
    private fun ipv6Of(host: String): IntArray? =
        if (host.startsWith("[") && host.endsWith("]")) ipv6Text(host.substring(1, host.length - 1)) else null

    /** The four octets of an IPv4 literal, or of an IPv4-mapped IPv6 literal (::ffff:a.b.c.d); null for names and other IPv6. */
    private fun ipv4Of(host: String): IntArray? {
        ipv4Text(host)?.let { return it }
        val words = ipv6Of(host) ?: return null
        if (words.take(5).any { it != 0 } || words[5] != 0xFFFF) return null
        return intArrayOf(words[6] shr 8, words[6] and 0xFF, words[7] shr 8, words[7] and 0xFF)
    }

    /** Four decimal octets, each at most three digits and at most 255; null for any other text. */
    private fun ipv4Text(text: String): IntArray? {
        val parts = text.split('.')
        if (parts.size != 4 || parts.any { part -> part.isEmpty() || part.length > 3 || part.any { it !in '0'..'9' } }) return null
        val octets = IntArray(4) { parts[it].toInt() }
        return octets.takeIf { values -> values.all { it <= 255 } }
    }

    /** IPv6 text as eight 16-bit groups: compressed with one "::" or expanded, with an optional dotted IPv4 tail. Null when malformed. */
    private fun ipv6Text(text: String): IntArray? {
        val sides = text.split("::")
        if (sides.size > 2) return null
        val head = groups(sides[0]) ?: return null
        val tail = if (sides.size == 2) groups(sides[1]) ?: return null else emptyList()
        val missing = 8 - head.size - tail.size
        if (if (sides.size == 2) missing < 1 else missing != 0) return null
        return (head + List(missing) { 0 } + tail).toIntArray()
    }

    /** The 16-bit groups written in [part] (one side of "::"); a dotted IPv4 tail counts as two groups and must come last. */
    private fun groups(part: String): List<Int>? {
        if (part.isEmpty()) return emptyList()
        val pieces = part.split(':')
        val words = ArrayList<Int>()
        for ((index, piece) in pieces.withIndex()) {
            if ('.' in piece) {
                val octets = ipv4Text(piece)?.takeIf { index == pieces.lastIndex } ?: return null
                words += (octets[0] shl 8) or octets[1]
                words += (octets[2] shl 8) or octets[3]
            } else {
                if (piece.length !in 1..4 || piece.any { it.digitToIntOrNull(16) == null }) return null
                words += piece.toInt(16)
            }
        }
        return words
    }

    private fun hostOf(endpoint: URI): String = endpoint.host.orEmpty().lowercase()
}
