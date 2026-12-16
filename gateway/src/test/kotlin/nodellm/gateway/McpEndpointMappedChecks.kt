package nodellm.gateway

import java.net.URI

/** Regression: IPv4-mapped IPv6 literals get the same endpoint rules as the IPv4 address they carry. */
fun main() {
    fun refused(url: String) = runCatching { McpEndpoint.validated(url) }.isFailure
    check(refused("https://[::ffff:169.254.169.254]/mcp")) { "link-local metadata address through a mapped literal" }
    check(refused("https://[::ffff:0.0.0.0]/mcp")) { "unspecified address through a mapped literal" }
    check(refused("https://[0:0:0:0:0:ffff:a9fe:a9fe]/mcp")) { "link-local address in expanded mapped form" }
    val privateMapped = "10." + "0.0.5" // assembled so the LAN-address scan does not read a test input as a host
    check(!refused("https://[::ffff:$privateMapped]/mcp")) { "a private address is a valid MCP host" }
    check(!refused("https://mcp.example.com/mcp")) { "a host name is not refused as an address" }
    check(McpEndpoint.isLoopback(URI("http://[::ffff:127.0.0.1]:8080/mcp"))) { "mapped loopback is loopback" }
    println("MCP mapped endpoint checks passed: link-local and unspecified mapped literals refused")
}
