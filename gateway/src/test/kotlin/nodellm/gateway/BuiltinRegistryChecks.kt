package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.*

private val calcArguments = mapOf("server" to "Built-in tools", "tool" to "calc", "arguments" to "{\"expression\":\"17*23\"}")

/** mcp.call returns a JSON page: its text and the untrusted-data flag the model reads. */
private fun pageText(output: String): Pair<String, Boolean> = ModelJson.parse(output).asJsonObject.let { it.get("text").asString to (it.get("contentTrusted").asBoolean == false) }

private fun builtinServers(directory: java.io.File? = java.nio.file.Files.createTempDirectory("mcp-builtin").toFile()): McpServers =
    McpServers(directory, McpMemoryVault(), { 0L }, BuiltinTools.standard({ 0L }, DeviceStatusSource.NONE)) { _, _, _ -> error("no external server in this check") }

/** Host check: the built-in server through the MCP registry: discovery, mcp.tools, mcp.call, ASK approval, disabled state and persistence. */
fun main() {
    val user = Identity("user-1", "client-1", Role.USER, Scopes.user)
    val servers = builtinServers()

    // Listing: the built-in server is first, enabled by default, with no URL and no token.
    val server = servers.all().single()
    check(server.id == BuiltinTools.SERVER_ID && server.name == "Built-in tools" && server.enabled && server.url.isEmpty() && !server.hasToken) { "the built-in server is first and enabled" }
    check(servers.list().isEmpty()) { "the master's own servers do not include the built-in one" }
    check(servers.discover().tools.map { it.second.name }.containsAll(listOf("calc", "utc_time", "word_count", "device_status"))) { "discovery lists the built-in tools" }

    // mcp.tools: search by words, read-only, untrusted wrapping.
    val found = McpFindTool(servers).execute(user, mapOf("query" to "multiply")) { false }
    check("server Built-in tools, tool calc" in found.output && found.metadata["contentTrusted"] == false) { "mcp.tools finds calc by a word of its description" }
    check("server Built-in tools, tool calc" in McpFindTool(servers).execute(user, mapOf("query" to "arithmetic")) { false }.output) { "mcp.tools finds calc by another word" }
    check("No MCP tool matches" in McpFindTool(servers).execute(user, mapOf("query" to "zebra")) { false }.output) { "an unmatched query finds nothing" }

    // mcp.call: the built-in server answers to its name and its id; results are wrapped as untrusted data.
    val call = McpCallTool(servers).execute(user, calcArguments) { false }
    check(pageText(call.output) == ("391" to true) && !call.failed && call.metadata["contentTrusted"] == false) { "mcp.call Built-in tools calc returns 391 as untrusted data" }
    check(servers.call("builtin", "calc", JsonObject().apply { addProperty("expression", "2^10") }) == ("1024" to false)) { "the id builtin answers too" }
    check(runCatching { servers.call("Built-in tools", "nope", JsonObject()) }.exceptionOrNull()?.message == "Tool nope is not available on Built-in tools") { "an unknown tool is refused by name" }
    val bad = McpCallTool(servers).execute(user, calcArguments + ("arguments" to "{\"expression\":\"2+\"}")) { false }
    check(bad.failed && pageText(bad.output) == ("The expression ends unexpectedly" to true)) { "a bad argument is a failed, untrusted result" }
    check(BuiltinTools.answersTo("builtin") && BuiltinTools.answersTo("Built-in tools") && !BuiltinTools.answersTo("weather")) { "only the built-in names reach the built-in server" }

    // Lanes: a call to the built-in server is local work; a call to another server waits on the network.
    check(ToolLane.of(ToolRun(user, "mcp.call", calcArguments, 0L)) == ToolLane.LOCAL) { "built-in calls run on the local lane" }
    check(ToolLane.of(ToolRun(user, "mcp.call", mapOf("server" to "weather", "tool" to "x", "arguments" to "{}"), 0L)) == ToolLane.NETWORK) { "other servers stay on the network lane" }
    check(ToolLane.of(ToolRun(user, "mcp.tools", mapOf("query" to "*"), 0L)) == ToolLane.NETWORK) { "discovery stays on the network lane" }

    // The built-in server cannot be removed, takes no token, and its name is taken for other servers.
    check(runCatching { servers.remove(BuiltinTools.SERVER_ID) }.exceptionOrNull()?.message.orEmpty().contains("cannot be removed")) { "the built-in server cannot be removed" }
    check(runCatching { servers.update(BuiltinTools.SERVER_ID, null, null, "abcdefgh12") }.exceptionOrNull() is IllegalArgumentException) { "no token for the built-in server" }
    check(runCatching { servers.add("built-in tools", "https://mcp.example/mcp", null) }.exceptionOrNull()?.message == "A server with this name exists") { "the name is reserved" }

    // Disabled: the model sees no built-in tool, and a direct call says the server is disabled.
    servers.update(BuiltinTools.SERVER_ID, false, null, null)
    check(!McpCallTool(servers).definition.ready && !McpFindTool(servers).definition.ready) { "nothing is offered while the built-in server is disabled" }
    check(runCatching { servers.call("Built-in tools", "calc", JsonObject()) }.exceptionOrNull()?.message == "MCP server disabled: Built-in tools") { "a disabled built-in server says so" }
    check(servers.discover().tools.isEmpty()) { "disabled built-in tools are not discovered" }
    servers.update(BuiltinTools.SERVER_ID, true, null, null)

    // A disabled tool is not listed and cannot be called.
    servers.update(BuiltinTools.SERVER_ID, null, setOf("calc"), null)
    check(servers.discover().tools.none { it.second.name == "calc" } && runCatching { servers.call("Built-in tools", "calc", JsonObject()) }.isFailure) { "a disabled tool is off" }
    servers.update(BuiltinTools.SERVER_ID, null, emptySet(), null)

    // Persistence: the master's choice is kept in builtin.json and read back by a new registry.
    val directory = java.nio.file.Files.createTempDirectory("mcp-builtin-state").toFile()
    builtinServers(directory).update(BuiltinTools.SERVER_ID, false, setOf("utc_time"), null)
    check(java.io.File(directory, "builtin.json").isFile && !java.io.File(directory, "servers.json").exists()) { "the built-in settings are a file of their own" }
    val reopened = builtinServers(directory).all().single()
    check(!reopened.enabled && reopened.disabledTools == setOf("utc_time")) { "the settings survive a restart" }

    // ASK: a model's mcp.call waits for the master, and runs only after approval.
    val asked = ConversationFixture(nodeTools = listOf(McpFindTool(servers), McpCallTool(servers)), rules = mapOf("mcp.tools" to Decision.ALLOW, "mcp.call" to Decision.ASK))
    asked.use { fixture ->
        val waiting = fixture.broker.submit(fixture.first, McpCallTool.NAME, calcArguments)
        check(waiting["state"] == "WAITING_APPROVAL") { "an mcp.call to the built-in server waits for approval: ${waiting["state"]}" }
        val id = waiting["id"] as String
        check(fixture.broker.result(fixture.first, id)?.get("result") == null) { "nothing runs before approval" }
        fixture.broker.approve(fixture.master, Channel.NATIVE, id, true)
        awaitConversationCheck { (fixture.broker.result(fixture.first, id)?.get("state") as? String) == "COMPLETED" }
        check(pageText((fixture.broker.result(fixture.first, id)?.get("result") as ToolExecution).output) == ("391" to true)) { "the approved call returns 391" }
    }
    ConversationFixture(nodeTools = listOf(McpCallTool(servers)), rules = mapOf("mcp.call" to Decision.ASK)).use { fixture ->
        val id = fixture.broker.submit(fixture.first, McpCallTool.NAME, calcArguments)["id"] as String
        fixture.broker.approve(fixture.master, Channel.NATIVE, id, false)
        check(fixture.broker.result(fixture.first, id)?.get("state") == "CANCELLED") { "a refused approval never runs the tool" }
    }

    // masterOnly: a client identity is denied both built-in-routed tools.
    val policy = ToolPolicy(mapOf(McpCallTool.NAME to Decision.ALLOW, McpFindTool.NAME to Decision.ALLOW), masterOnly = setOf(McpFindTool.NAME, McpCallTool.NAME))
    check(policy.decide(ToolRequest(user, "c", McpCallTool.NAME, "d", user.userId), now = 0L) == Decision.DENY) { "a client cannot call mcp.call" }
    check(policy.decide(ToolRequest(user, "c", McpFindTool.NAME, "d", user.userId), now = 0L) == Decision.DENY) { "a client cannot search mcp.tools" }
    println("Built-in server registry checks passed: listing, mcp.tools search, mcp.call by name and id, untrusted results, local lane, no removal or token, disabled state, persisted settings, ASK approval, masterOnly")
}
