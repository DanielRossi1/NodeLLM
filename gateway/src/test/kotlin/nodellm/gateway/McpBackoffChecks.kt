package nodellm.gateway

/** P0 item 2: a failed server is skipped for 60 s, 2 min, then 5 min; success or the master's retry clears it. */
fun main() {
    check(McpBackoff.delayMillis(1) == 60_000L && McpBackoff.delayMillis(2) == 120_000L && McpBackoff.delayMillis(3) == 300_000L &&
        McpBackoff.delayMillis(9) == 300_000L) { "backoff steps are 60 s, 120 s, 300 s (cap)" }

    var now = 0L
    val down = McpScriptedServer("down")
    down.failing = true
    val registry = McpServers(null, McpMemoryVault(), { now }) { _, _, _ -> down.connection() }
    val server = registry.add("down", "https://mcp.example/mcp", null)
    registry.update(server.id, true, null, null)

    // First failure: reported once with its wait, and the next discovery does not dial at all.
    val first = McpFindTool(registry).execute(mcpIdentity, mapOf("query" to "*")) { false }.output
    check("server down unreachable (retry in 60 s)" in first && down.dials == 1) { "first failure is reported: $first" }
    check(first.split("unreachable").size == 2) { "the notice appears once per server" }
    McpFindTool(registry).execute(mcpIdentity, mapOf("query" to "*")) { false }
    check(down.dials == 1) { "a server in the negative cache is not dialled" }
    check(runCatching { registry.tools(server.id) }.exceptionOrNull() is McpUnavailable) { "a direct listing is held back too" }
    val stored = registry.list().single()
    check(registry.status(stored).state == "unreachable" && registry.status(stored).retryInSeconds == 60L) { "health reports the wait" }

    now += 59_000; McpFindTool(registry).execute(mcpIdentity, mapOf("query" to "*")) { false }
    check(down.dials == 1) { "still inside the first window" }
    now += 1_001 // 60 s passed: one retry, which fails again and doubles the wait
    McpFindTool(registry).execute(mcpIdentity, mapOf("query" to "*")) { false }
    check(down.dials == 2 && registry.status(stored).retryInSeconds == 120L) { "second failure waits 120 s: dials=${down.dials}" }
    now += 120_001
    McpFindTool(registry).execute(mcpIdentity, mapOf("query" to "*")) { false }
    check(down.dials == 3 && registry.status(stored).retryInSeconds == 300L) { "third failure waits 300 s" }
    now += 300_001
    McpFindTool(registry).execute(mcpIdentity, mapOf("query" to "*")) { false }
    check(down.dials == 4 && registry.status(stored).retryInSeconds == 300L) { "the wait is capped at 300 s" }

    // The master's Retry bypasses the window; a success resets the negative cache and the positive cache then serves.
    down.failing = false
    check(registry.tools(server.id, refresh = true).map { it.name } == listOf("get_weather") && down.dials == 5) { "retry reconnects at once" }
    check(registry.status(stored).state == "enabled") { "success clears the negative cache" }
    registry.tools(server.id); check(down.dials == 5) { "the ten-minute tool cache still applies after success" }

    // A failure after a success starts again at 60 s, not at the old step.
    now += 600_001; down.failing = true
    McpFindTool(registry).execute(mcpIdentity, mapOf("query" to "*")) { false }
    check(registry.status(stored).retryInSeconds == 60L) { "a new failure after success restarts at 60 s" }
    // A discovery timeout keeps a refused credential refused: the hold is not an unreachable server.
    val refusedHold = McpBackoff { 0L }
    refusedHold.failed("held", refused = true)
    refusedHold.hold("held")
    check(refusedHold.refused("held") && refusedHold.entry("held")?.refused == true) { "hold keeps a refused server refused" }
    println("MCP backoff checks passed: 60 s, 120 s, 300 s cap, no dial inside the window, retry and success reset")
}
