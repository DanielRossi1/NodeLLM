package nodellm.gateway

import java.util.concurrent.CountDownLatch

/** One incident counts once: a missed deadline confirmed by its late failure waits 60 s, not 120 s; an enable change clears the hold. */
fun main() {
    var now = 0L
    val release = CountDownLatch(1)
    val slow = McpScriptedServer("slow").also { it.hold = release; it.failing = true }
    val registry = McpServers(null, McpMemoryVault(), { now }) { _, _, _ -> slow.connection() }
    registry.discoveryDeadlineMillis = 200
    val server = registry.add("slow", "https://slow.example/mcp", null)
    registry.update(server.id, true, null, null)

    val first = McpFindTool(registry).execute(mcpIdentity, mapOf("query" to "*")) { false }.output
    check("server slow unreachable (retry in 60 s)" in first) { "a missed deadline is reported with the first wait: $first" }
    val stored = registry.list().single()
    check(registry.status(stored).retryInSeconds == 60L) { "the server is held for the first wait" }

    // The late attempt fails later on the same incident: the wait is still the first step, counted once.
    now = 10_000
    release.countDown()
    val until = System.nanoTime() + 5_000_000_000L
    while (registry.status(stored).retryInSeconds != 60L && System.nanoTime() < until) Thread.sleep(5)
    check(registry.status(stored).retryInSeconds == 60L) { "one incident counts once: retry ${registry.status(stored).retryInSeconds}" }

    // Disabling and enabling again clears the held-back state at once.
    now = 20_000
    check(runCatching { registry.tools(server.id) }.exceptionOrNull() is McpUnavailable) { "still held back inside the window" }
    registry.update(server.id, false, null, null)
    registry.update(server.id, true, null, null)
    check(registry.status(registry.list().single()).state == "enabled") { "an enable change clears the negative cache" }
    println("MCP hold checks passed: a missed deadline counts once, an enable change clears the hold")
}
