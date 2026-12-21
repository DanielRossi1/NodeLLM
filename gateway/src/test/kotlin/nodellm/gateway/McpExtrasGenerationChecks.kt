package nodellm.gateway

import com.google.gson.JsonObject
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Regression: extrasOf cached a listing fetched before update() or remove(), so a server's stale resources and prompts survived
 * the change. A listing that finishes after a generation change is not cached: the next listing reaches the server again.
 */
fun main() {
    val fetching = CountDownLatch(1)
    val release = CountDownLatch(1)
    val opens = AtomicInteger()
    val client: (String, String?, TlsTrust) -> McpConnection = { _, _, _ ->
        opens.incrementAndGet()
        object : McpConnection {
            override fun tools(): List<McpClient.Tool> = emptyList()
            override fun call(name: String, arguments: JsonObject): Pair<String, Boolean> = error("Unused")
            override fun resources(): List<McpClient.Resource> {
                fetching.countDown()
                release.await(5, TimeUnit.SECONDS)
                return listOf(McpClient.Resource("mem://stale", "stale", "fetched before the update", "text/plain"))
            }
        }
    }
    val servers = McpServers(Files.createTempDirectory("mcp-extras").toFile(), McpMemoryVault(), client = client)
    val server = servers.add("notes", "http://127.0.0.1:9/mcp", null, allowUnencrypted = true)
    servers.update(server.id, enabled = true, disabledTools = null, token = null)
    val listing = Thread { servers.extrasOf(server) }.apply { isDaemon = true; start() }
    check(fetching.await(5, TimeUnit.SECONDS)) { "the listing never reached the server" }
    servers.update(server.id, enabled = true, disabledTools = null, token = "rotated-token-1")
    release.countDown()
    listing.join(5_000)
    check(!listing.isAlive) { "the stale listing ended" }
    servers.extrasOf(server)
    check(opens.get() == 2) { "the stale listing was not cached: the next listing reached the server again (opens=${opens.get()})" }
    println("MCP extras generation checks passed: a listing overtaken by an update is not cached")
}
