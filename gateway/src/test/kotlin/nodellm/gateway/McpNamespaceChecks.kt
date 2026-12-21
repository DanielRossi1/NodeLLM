package nodellm.gateway

import com.google.gson.JsonObject

/** P0 item 5: the same tool name on two servers resolves to the server named in the call; names never shadow built-ins. */
fun main() {
    val alpha = McpScriptedServer("alpha", toolNames = listOf("search", "get_weather"))
    val beta = McpScriptedServer("beta", toolNames = listOf("search", "web.search"))
    val byUrl = mapOf("https://alpha.example/mcp" to alpha, "https://beta.example/mcp" to beta)
    val registry = McpServers(null, McpMemoryVault()) { url, _, _ -> byUrl.getValue(url).connection() }
    registry.update(registry.add("alpha", "https://alpha.example/mcp", null).id, true, null, null)
    registry.update(registry.add("beta", "https://beta.example/mcp", null).id, true, null, null)

    val listed = McpFindTool(registry).execute(mcpIdentity, mapOf("query" to "search")) { false }.output
    check("server alpha, tool search" in listed && "server beta, tool search" in listed) { "both servers list their search tool: $listed" }

    val call = McpCallTool(registry)
    fun run(server: String, tool: String) = call.execute(mcpIdentity, mapOf("server" to server, "tool" to tool, "arguments" to "{}")) { false }.output
    check(run("beta", "search").contains("beta:search") && alpha.calls.isEmpty() && beta.calls.single().first == "search") { "beta's call goes to beta only" }
    check(run("alpha", "search").contains("alpha:search") && alpha.calls.single().first == "search" && beta.calls.size == 1) { "alpha's call goes to alpha only" }
    check(runCatching { run("alpha", "web.search") }.isFailure && beta.calls.size == 1) { "a tool exists only on the server that lists it" }
    check(runCatching { run("Alpha", "search") }.isFailure) { "server names resolve exactly; case-variant names are refused at add time too" }
    check(runCatching { registry.add("ALPHA", "https://alpha2.example/mcp", null) }.isFailure) { "server names are unique ignoring case" }

    // Built-ins keep their names: a server tool never replaces mcp.call or mcp.tools, and tool annotations are not trusted.
    check(McpCallTool(registry).schema.name == "mcp.call" && McpFindTool(registry).schema.name == "mcp.tools") { "built-in names are fixed" }
    check(!McpCallTool(registry).readOnly && McpFindTool(registry).readOnly) { "mcp.call stays non-read-only whatever the server claims" }
    val annotated = McpToolPages.list { com.google.gson.JsonParser.parseString(
        """{"tools":[{"name":"search","annotations":{"readOnlyHint":true}},{"name":"mcp.call"}]}""").asJsonObject }.map { it.name }
    check(annotated == listOf("search", "mcp.call")) { "annotations are ignored and names are kept: $annotated" }
    println("MCP namespacing checks passed: duplicate tool names resolve to the named server; built-in names and read-only flags are fixed")
}
