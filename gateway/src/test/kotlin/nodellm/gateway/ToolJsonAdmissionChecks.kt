package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonParser
import nodellm.core.*
import java.util.concurrent.atomic.AtomicInteger

private val owner = Identity("json-owner", "json-client", Role.USER, Scopes.user)
private val master = Identity("json-master", "native", Role.MASTER, Scopes.user)
private val executor = object : ToolExecutor {
    override fun definitions() = emptyList<ToolDefinition>()
    override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution = error("Unused platform lane")
}

private fun tool(name: String, validateArguments: (Map<String, String>) -> Unit, executeCall: () -> ToolExecution) = object : NodeTool {
    override val definition = ToolDefinition(name, name, true, "")
    override val schema = ModelTool(name, "Owned fixture", "value", "Value")
    override val readOnly = false
    override fun validate(arguments: Map<String, String>) = validateArguments(arguments)
    override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean) = executeCall()
}

private fun mcp() {
    val vault = object : SecretVault {
        override fun read(slot: String): String? = error("No secrets used")
        override fun save(slot: String, secret: String) = error("No secrets used")
    }
    val call = McpCallTool(McpServers(null, vault, client = { _, _, _ -> error("No connection allowed") }))
    val executions = AtomicInteger()
    val node = tool(McpCallTool.NAME, call::validate) { executions.incrementAndGet(); error("No remote call allowed") }
    ToolBroker(ToolPolicy(mapOf(McpCallTool.NAME to Decision.ASK)), executor, { true }, nodeTools = listOf(node)).use { broker ->
        val values = mapOf("server" to "owned", "tool" to "echo", "arguments" to "[")
        val error = runCatching { broker.submit(owner, McpCallTool.NAME, values, "auto_allowed") }.exceptionOrNull()
        check(!broker.busy() && broker.pending(master, Channel.NATIVE).isEmpty())
        val good = broker.submit(owner, McpCallTool.NAME, values + ("arguments" to "{}"), "auto_allowed")
        check(good["state"] == "WAITING_APPROVAL" && executions.get() == 0)
        check(broker.cancel(owner, good["id"] as String))
        println(Gson().toJson(mapOf("case" to "mcp", "invalidException" to error?.javaClass?.name,
            "validState" to good["state"], "executions" to executions.get())))
        check(error is IllegalArgumentException) { "Malformed MCP JSON not normalized: $error" }
    }
}

private fun validator() {
    val failure = IllegalStateException("Owned validator fault")
    val node = tool("fixture.validate", { throw failure }) { error("No execution allowed") }
    ToolBroker(ToolPolicy(mapOf(node.definition.id to Decision.ALLOW)), executor, { true }, nodeTools = listOf(node)).use { broker ->
        check(runCatching { broker.submit(owner, node.definition.id, emptyMap()) }.exceptionOrNull() === failure)
        check(!broker.busy())
    }
    println("Unrelated validator failure remains visible; no admission")
}

private fun worker() {
    val executions = AtomicInteger()
    val node = tool("fixture.worker", { }) {
        executions.incrementAndGet(); JsonParser.parseString("["); error("Malformed fixture must throw")
    }
    ToolBroker(ToolPolicy(mapOf(node.definition.id to Decision.ALLOW)), executor, { true }, nodeTools = listOf(node)).use { broker ->
        val id = broker.submit(owner, node.definition.id, emptyMap(), "auto_allowed")["id"] as String
        awaitConversationCheck { broker.result(owner, id)?.get("state") == "FAILED" && !broker.busy() }
        check(executions.get() == 1 && !broker.busy())
    }
    println("Worker JSON failure is terminal after one execution; no admission correction or replay")
}

fun main(args: Array<String>) {
    when (args.singleOrNull()) { "mcp" -> mcp(); "validator" -> validator(); "worker" -> worker(); else -> { mcp(); validator(); worker() } }
    println("Tool JSON admission checks passed: no invalid run/approval, policy retained and worker failures not replayed")
}
