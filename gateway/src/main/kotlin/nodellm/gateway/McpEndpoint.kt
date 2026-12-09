package nodellm.gateway

import java.net.URI

/** Endpoint rules for master-configured MCP servers. */
object McpEndpoint {
    private val loopbackLiteral = Regex("127\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}")
    /** A bearer token travels only over https, or to loopback for local tests: plain http on a LAN would expose it. */
    fun requireBearerTransport(endpoint: URI) {
        val host = endpoint.host.orEmpty().lowercase()
        val loopback = host == "localhost" || host == "[::1]" || host.matches(loopbackLiteral)
        require(endpoint.scheme == "https" || loopback) {
            "The MCP token is sent only over https. Use an https:// endpoint, or localhost for a local test server." }
    }
    /** Master-entered endpoint: http(s) only, no credentials in the URL, no fragments. */
    fun validated(value: String): URI {
        val uri = URI(value.trim())
        require(uri.scheme in setOf("https", "http") && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.fragment == null) {
            "Use an http(s) MCP endpoint URL without credentials" }
        return uri
    }
}
