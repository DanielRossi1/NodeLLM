package nodellm.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Regressions from the MCP audit: unrepresentable tool names, discovery re-fetched per call, bearer tokens on plain http. */
fun main() {
    // Tool names longer than the mcp.call limit (64) were cut to 64 characters, so calls reached a name the server never offered.
    val longName = "a".repeat(70)
    val page = JsonParser.parseString("""{"tools":[{"name":"$longName","description":"d"},{"name":"ok","description":"x"},{"name":"ok","description":"dup"}]}""").asJsonObject
    val listed = McpToolPages.list { page }.map { it.name }
    check(listed == listOf("ok")) { "unrepresentable and duplicate tool names are skipped: $listed" }

    // usable() lists tools, resources and prompts for every enabled server; the second call must reuse the discovery.
    val secrets = mutableMapOf<String, String>()
    val vault = object : SecretVault {
        override fun read(slot: String) = secrets[slot]
        override fun save(slot: String, secret: String) { if (secret.isBlank()) secrets.remove(slot) else secrets[slot] = secret }
    }
    val opened = mutableListOf<String>()
    val connection = object : McpConnection {
        override fun tools() = listOf(McpClient.Tool("get_weather", "Weather", null))
        override fun resources() = listOf(McpClient.Resource("file:///a", "a", "", "text/plain"))
        override fun prompts() = listOf(McpClient.Prompt("p", ""))
        override fun call(name: String, arguments: JsonObject): Pair<String, Boolean> = "ok" to false
    }
    val servers = McpServers(null, vault, { 0L }) { url, _, _ -> opened += url; connection }.withoutBuiltin()
    servers.update(servers.add("weather", "https://mcp.example/mcp", null).id, true, null, null)
    check(servers.usable().size == 1 && servers.usableResources().size == 1 && servers.usablePrompts().size == 1)
    val afterFirst = opened.size
    servers.usable(); servers.usableResources(); servers.usablePrompts()
    check(opened.size == afterFirst) { "discovery is cached: $afterFirst connections then ${opened.size}" }

    // A bearer token must never be accepted for a plain-http LAN endpoint: refuse it at add time, not at the first call.
    check(runCatching { servers.add("lan", "http://192.168.1.20/mcp", "abcdefgh12") }.isFailure) { "token over http is refused when saved" }
    check(servers.list().none { it.name == "lan" } && secrets.values.none { it == "abcdefgh12" })
}
