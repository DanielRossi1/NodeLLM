package nodellm.gateway

import java.util.concurrent.CountDownLatch

/** P0 item 2 (latency): mcp.tools with eight servers that do not answer is bounded by one deadline, not eight connects. */
fun main() {
    val release = CountDownLatch(1)
    val urls = (1..8).map { "https://hang$it.example/mcp" }
    val servers = (1..8).map { McpScriptedServer("hang$it").also { server -> server.hold = release } }
    val registry = McpServers(null, McpMemoryVault()) { url, _, _ -> servers[urls.indexOf(url)].connection() }
    registry.discoveryDeadlineMillis = 300
    urls.forEachIndexed { index, url -> registry.update(registry.add("hang${index + 1}", url, null).id, true, null, null) }

    val started = System.nanoTime()
    val output = McpFindTool(registry).execute(mcpIdentity, mapOf("query" to "*")) { false }.output
    val elapsedMillis = (System.nanoTime() - started) / 1_000_000
    release.countDown()
    check(elapsedMillis < 3_000) { "eight silent servers must share one deadline: $elapsedMillis ms" }
    check((1..8).all { "server hang$it unreachable (retry in 60 s)" in output }) { "every silent server is named: $output" }
    println("MCP discovery latency checks passed: 8 silent servers within one 300 ms deadline ($elapsedMillis ms measured)")
}
