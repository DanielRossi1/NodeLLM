package nodellm.gateway

import nodellm.core.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** An MCP endpoint that accepts connections and never sends a byte; close() releases the held clients. */
private class SilentMcpServer : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val held = CopyOnWriteArrayList<Socket>()
    val url = "http://127.0.0.1:${socket.localPort}/mcp"
    private val acceptor = Thread({ runCatching { while (true) held += socket.accept() } }, "silent-mcp-accept").apply { isDaemon = true; start() }
    override fun close() { socket.close(); held.forEach { it.close() } }
}

private fun silentRegistry(url: String): McpServers {
    val directory = Files.createTempDirectory("tool-lane").toFile()
    return McpServers(directory, McpMemoryVault(), client = { target, secret, _ -> McpClient(target, secret, 5_000, HttpMcpTransport(network = nodellm.android.JavaMcpNetwork)) }).also { servers ->
        val server = servers.add("weather", url, null, allowUnencrypted = true)
        servers.update(server.id, enabled = true, disabledTools = null, token = null)
    }
}

private val master = Identity("lane-master", "native", Role.MASTER, setOf("inference:submit"))
private const val SHORT_BOUND_MILLIS = 3_000L

/** Waits until run [id] of [identity] reaches [state] on [broker], failing the check after [timeoutMillis]. */
private fun awaitState(broker: ToolBroker, identity: Identity, id: String, state: String, timeoutMillis: Long = 10_000) {
    val deadline = System.nanoTime() + timeoutMillis * 1_000_000
    while (broker.result(identity, id)?.get("state") != state) { check(System.nanoTime() < deadline) { "run $id never reached $state" }; Thread.sleep(5) }
}

/** Tool worker threads still alive; close() must leave none behind. */
private fun toolThreadsAlive(): List<String> = Thread.getAllStackTraces().keys.filter { it.isAlive && it.name.startsWith("nodellm-tools") }.map { it.name }

/** Threads end asynchronously after shutdownNow(), so the leak check waits up to [timeoutMillis] for them to exit. */
private fun awaitNoToolThreads(timeoutMillis: Long = 5_000) {
    val deadline = System.nanoTime() + timeoutMillis * 1_000_000
    while (toolThreadsAlive().isNotEmpty() && System.nanoTime() < deadline) Thread.sleep(20)
    check(toolThreadsAlive().isEmpty()) { "tool threads left after close: ${toolThreadsAlive()}" }
}

private fun fixtureNodeTool(name: String, body: () -> ToolExecution): NodeTool = object : NodeTool {
    override val definition = ToolDefinition(name, name, true, "")
    override val schema = ModelTool(name, "Fixture", "value", "Value")
    override val readOnly = true
    override fun validate(arguments: Map<String, String>) = Unit
    override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution = body()
}

fun main() {
    // A held network call (never answered) must not keep local tools waiting.
    val silent = SilentMcpServer()
    ConversationFixture(nodeTools = listOf(McpCallTool(silentRegistry(silent.url))), rules = mapOf("mcp.call" to Decision.ALLOW, "user.ask" to Decision.ALLOW)).use { fixture ->
        val broker = fixture.broker
        val held = broker.submit(fixture.first, "mcp.call", mapOf("server" to "weather", "tool" to "lookup", "arguments" to "{}"))["id"] as String
        awaitState(broker, fixture.first, held, "RUNNING")
        val started = System.nanoTime()
        val code = broker.submit(fixture.first, "code.run", mapOf("language" to "javascript", "code" to "print(6 * 7)"))["id"] as String
        awaitState(broker, fixture.first, code, "COMPLETED", SHORT_BOUND_MILLIS)
        check((System.nanoTime() - started) / 1_000_000 < SHORT_BOUND_MILLIS) { "code.run waited behind a silent MCP server" }
        val question = broker.submit(fixture.first, "user.ask", mapOf("question" to "Colour?", "choices" to "[\"Red\",\"Blue\",\"Green\"]"))["id"] as String
        check(broker.answer(fixture.first, question, "blue")?.get("state") == "COMPLETED") { "user.ask did not complete while MCP was held" }
        check(broker.result(fixture.first, held)?.get("state") == "RUNNING") { "the held call is still running" }
        // Cancel reaches the network lane: the call is cancelled at once, its thread ends when the wait is released.
        check(broker.cancel(fixture.first, held)) { "cancel accepted" }
        check(broker.result(fixture.first, held)?.get("state") == "CANCELLED") { "cancelled run reports CANCELLED" }
        silent.close()
        val deadline = System.nanoTime() + 15_000_000_000L
        while (broker.busy()) { check(System.nanoTime() < deadline) { "cancelled network call never returned" }; Thread.sleep(20) }
    }
    awaitNoToolThreads()

    // Stop reaches a running network tool: its cancelled() turns true, and close() ends the lane without leaking threads.
    val observed = AtomicBoolean(false)
    val running = CountDownLatch(1)
    val executor = object : ToolExecutor {
        override fun definitions() = listOf(ToolDefinition("web.search", "Search", true, ""))
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
            running.countDown()
            val deadline = System.nanoTime() + 10_000_000_000L
            // close() interrupts the lane thread, so the sleep may end by interrupt; the stop is what must be visible.
            try { while (!cancelled() && System.nanoTime() < deadline) Thread.sleep(5) } catch (_: InterruptedException) { }
            observed.set(cancelled())
            return ToolExecution("stopped")
        }
    }
    val broker = ToolBroker(ToolPolicy(mapOf("web.search" to Decision.ALLOW)), executor, { true })
    val search = broker.submit(master, "web.search", mapOf("query" to "lanes"))["id"] as String
    check(running.await(5, TimeUnit.SECONDS)) { "web.search never started" }
    broker.close()
    val deadline = System.nanoTime() + 5_000_000_000L
    while (!observed.get() && System.nanoTime() < deadline) Thread.sleep(5)
    check(observed.get()) { "stop did not reach the running network tool" }
    check(broker.result(master, search)?.get("state") in setOf("CANCELLED", "COMPLETED")) { "a stopped search is terminal" }
    awaitNoToolThreads()
    // A blocked image search holds only the network lane: a master code run on the local lane completes meanwhile.
    val imageGate = CountDownLatch(1)
    val imageSearch = fixtureNodeTool("web.images") { imageGate.await(10, TimeUnit.SECONDS); ToolExecution("images") }
    val localProbe = fixtureNodeTool("local.probe") { ToolExecution("local") }
    val noExecutor = object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution = error("Unused")
    }
    ToolBroker(ToolPolicy(mapOf("web.images" to Decision.ALLOW, "local.probe" to Decision.ALLOW)), noExecutor, { true }, nodeTools = listOf(imageSearch, localProbe)).use { broker ->
        val held = broker.submit(master, "web.images", mapOf("query" to "lanes"))["id"] as String
        awaitState(broker, master, held, "RUNNING")
        val probe = broker.submit(master, "local.probe", mapOf("value" to "x"))["id"] as String
        awaitState(broker, master, probe, "COMPLETED", SHORT_BOUND_MILLIS)
        imageGate.countDown()
        awaitState(broker, master, held, "COMPLETED")
    }
    awaitNoToolThreads()
    // Network-bound tools (image search, browser pages, web and MCP) have their own lane; close and local tools do not.
    check(ToolLane.of("web.images") == ToolLane.NETWORK && ToolLane.of("browser.open") == ToolLane.NETWORK && ToolLane.of("browser.read") == ToolLane.NETWORK) { "page and image tools are network" }
    check(ToolLane.of("browser.close") == ToolLane.LOCAL && ToolLane.of("code.run") == ToolLane.LOCAL && ToolLane.of("user.ask") == ToolLane.LOCAL) { "close and local tools stay local" }
    println("Tool lane checks passed: a held MCP call leaves code.run and user.ask on time, cancel and stop reach the network lane, close leaves no tool threads")
}
