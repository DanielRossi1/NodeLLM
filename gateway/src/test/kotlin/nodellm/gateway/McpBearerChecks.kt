package nodellm.gateway

import java.net.URI

/** Regression (S4 F8): the MCP bearer token was sent over plain http to any host. It now needs https, or loopback. */
fun main() {
    for (secure in listOf("https://mcp.example.com/mcp", "https://127.0.0.1/mcp", "http://localhost:8787/mcp", "http://127.0.0.1:9/mcp", "http://[::1]:9/mcp"))
        McpEndpoint.requireBearerTransport(URI(secure))
    for (plain in listOf("http://192.0.2.20:8787/mcp", "http://mcp.example.com/mcp", "http://127.evil.example/mcp", "http://localhost.example/mcp", "http://198.51.100.5/mcp")) {
        val error = runCatching { McpEndpoint.requireBearerTransport(URI(plain)) }.exceptionOrNull()
        check(error is IllegalArgumentException && error.message?.contains("only over https") == true) { "$plain: ${error?.message}" }
    }
    // The client refuses before it opens any connection, so no network is touched here.
    val refused = runCatching { McpClient("http://192.0.2.20:9/mcp", "token", transport = HttpMcpTransport(network = nodellm.android.JavaMcpNetwork)).tools() }.exceptionOrNull()
    check(refused is IllegalArgumentException && refused.message?.contains("only over https") == true) { refused?.message ?: "no error" }
    println("MCP bearer checks passed: https and loopback only for a token, actionable refusal for LAN http, refused before any connection")
}
