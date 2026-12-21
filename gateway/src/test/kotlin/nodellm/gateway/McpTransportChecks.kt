package nodellm.gateway

import java.net.URI

/** P0 item 4: plain http only for loopback or local-network hosts with the server's acknowledgement; tokens never over LAN http. */
fun main() {
    fun accepted(url: String, acknowledged: Boolean, token: Boolean) = runCatching { McpEndpoint.requireTransport(URI(url), acknowledged, token) }.isSuccess
    check(accepted("https://example.com/mcp", false, true)) { "https with a token is accepted" }
    check(accepted("http://127.0.0.1:8080/mcp", true, true) && accepted("http://localhost/mcp", true, false)) { "loopback http with the acknowledgement" }
    check(accepted("http://192.168.1.20/mcp", true, false) && accepted("http://10.0.0.5/mcp", true, false) && accepted("http://172.20.0.1/mcp", true, false)) { "RFC 1918 addresses" }
    check(accepted("http://[fd00::5]/mcp", true, false) && accepted("http://nas.local/mcp", true, false)) { "IPv6 unique-local and .local names" }
    check(!accepted("http://192.168.1.20/mcp", false, false)) { "plain http without the acknowledgement is refused" }
    check(!accepted("http://192.168.1.20/mcp", true, true)) { "a token over LAN http is refused even with the acknowledgement" }
    check(!accepted("http://example.com/mcp", true, false) && !accepted("http://172.32.0.1/mcp", true, false) && !accepted("http://files.example/mcp", true, false)) { "public or unknown hosts are not plain-http targets" }
    for (blocked in listOf("http://169.254.10.1/mcp", "http://0.0.0.0/mcp", "https://169.254.1.1/mcp", "http://[fe80::1]/mcp", "http://[::]/mcp")) {
        check(runCatching { McpEndpoint.validated(blocked) }.isFailure) { "link-local or unspecified address refused: $blocked" }
    }

    val vault = McpMemoryVault()
    val lan = McpScriptedServer("lan")
    val registry = McpServers(null, vault) { _, _, _ -> lan.connection() }.withoutBuiltin()
    check(runCatching { registry.add("lan", "http://192.168.1.20/mcp", null) }.isFailure && registry.list().isEmpty()) { "add refuses plain http without the acknowledgement" }
    check(runCatching { registry.add("lan", "http://192.168.1.20/mcp", "abcdefgh12", allowUnencrypted = true) }.isFailure && registry.list().isEmpty() && vault.secrets.isEmpty()) { "no token is saved for LAN http" }
    val saved = registry.add("lan", "http://192.168.1.20/mcp", null, allowUnencrypted = true)
    check(saved.allowUnencrypted && !saved.enabled) { "the acknowledgement is stored, and the server still starts disabled" }
    registry.update(saved.id, true, null, null)
    check(registry.usable().size == 1) { "acknowledged LAN http connects" }
    registry.update(saved.id, null, null, null, allowUnencrypted = false)
    check(runCatching { registry.tools(saved.id, refresh = true) }.exceptionOrNull()?.message?.contains("Allow unencrypted connection") == true) { "withdrawn acknowledgement stops the connection" }
    check(registry.status(registry.list().single()).state == "enabled") { "a policy refusal is not an unreachable server" }
    val dialsBefore = lan.dials
    check(registry.discover().notices.single().contains("not used") && lan.dials == dialsBefore) { "discovery names the refused server without dialling" }
    check(registry.update(saved.id, null, null, null, allowUnencrypted = true).allowUnencrypted) { "acknowledgement can be restored" }

    // Health shows a refused credential.
    val refused = McpScriptedServer("refused").also { it.failing = true; it.failure = IllegalStateException("The MCP server refused the credentials (HTTP 401)") }
    val httpsRegistry = McpServers(null, vault) { _, _, _ -> refused.connection() }
    val https = httpsRegistry.add("refused", "https://mcp.example/mcp", null)
    httpsRegistry.update(https.id, true, null, null)
    httpsRegistry.discover()
    check(httpsRegistry.status(httpsRegistry.list().single()).state == "refused") { "a 401 is reported as refused" }
    check(httpsRegistry.discover().notices.single().startsWith("server refused refused the credentials")) { "a refusal is named as one, not as unreachable" }

    // Admin routes: the acknowledgement is accepted and returned; the token is never returned.
    val admin = McpAdminRoutes(McpServers(null, vault) { _, _, _ -> lan.connection() })
    val post = admin.handle("POST", "/api/admin/mcp", """{"name":"nas","url":"http://192.168.1.30/mcp","allowUnencrypted":true}""".toByteArray())!!
    check(post.status == 201 && "\"allowUnencrypted\":true" in post.body && "\"enabled\":false" in post.body) { post.body }
    check(admin.handle("POST", "/api/admin/mcp", """{"name":"nas2","url":"http://192.168.1.31/mcp"}""".toByteArray())!!.status == 400) { "http without the flag is a 400" }
    val listing = admin.handle("GET", "/api/admin/mcp", byteArrayOf())!!
    check(listing.status == 200 && "\"state\":\"disabled\"" in listing.body && "\"allowUnencrypted\":true" in listing.body) { listing.body }
    println("MCP transport checks passed: LAN and loopback http need the acknowledgement; tokens never over LAN http; link-local refused; health and admin fields")
}
