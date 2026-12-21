package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayInputStream

/**
 * Host check: mcp.tools lists what the server offers. A fake transport answers the MCP handshake and a paged tools/list,
 * so the whole path (McpClient, McpServers, McpFindTool) runs without sockets. Every listed tool keeps its name and
 * description; any tool left out by the query, the count cap or the size budget is named in a notice.
 */
private const val SESSION = "mcp-listing-session"

/** Serves [tools] in pages of [pageSize]; the cursor is the next offset. Each page reply is a JSON-RPC result. */
private class ListingTransport(private val tools: List<JsonObject>, private val pageSize: Int = tools.size) : McpTransport {
    override fun exchange(request: McpHttpRequest): McpHttpResponse {
        val body = request.body?.decodeToString() ?: return reply(202)
        val message = JsonParser.parseString(body).asJsonObject
        val method = message.get("method").asString
        val id = message.get("id")?.asInt ?: 0
        if (method == "initialize") return reply(200, rpc(id, JsonObject().apply { addProperty("protocolVersion", McpClient.PROTOCOL) }), mapOf("Mcp-Session-Id" to SESSION))
        if (request.headers["Mcp-Session-Id"] != SESSION) return reply(404)
        if (method == "notifications/initialized") return reply(202)
        check(method == "tools/list") { "The listing transport only answers tools/list, not $method" }
        val offset = message.getAsJsonObject("params").get("cursor")?.asString?.toInt() ?: 0
        val end = minOf(tools.size, offset + pageSize)
        return reply(200, rpc(id, JsonObject().apply {
            add("tools", JsonArray().apply { tools.subList(offset, end).forEach { add(it) } })
            if (end < tools.size) addProperty("nextCursor", end.toString())
        }))
    }

    private fun reply(status: Int, body: String = "", headers: Map<String, String> = emptyMap()) =
        McpHttpResponse(status, headers.mapKeys { it.key.lowercase() } + ("content-type" to "application/json"), ByteArrayInputStream(body.toByteArray()))
    private fun rpc(id: Int, result: JsonObject) = JsonObject().apply { addProperty("jsonrpc", "2.0"); addProperty("id", id); add("result", result) }.toString()
}

private fun tool(name: String, description: String, properties: Map<String, String> = mapOf("query" to "Search words")): JsonObject = JsonObject().apply {
    addProperty("name", name); addProperty("description", description)
    add("inputSchema", JsonObject().apply {
        addProperty("type", "object")
        add("properties", JsonObject().apply { properties.forEach { (argument, text) -> add(argument, JsonObject().apply { addProperty("type", "string"); addProperty("description", text) }) } })
    })
}

private fun listing(tools: List<JsonObject>, pageSize: Int = tools.size): McpServers {
    val servers = McpServers(null, McpMemoryVault(), { 0L }) { url, token, _ -> McpClient(url, token, transport = ListingTransport(tools, pageSize)) }
    return servers.withoutBuiltin().also { it.update(it.add("deepwiki", "https://mcp.example.invalid/mcp", null).id, true, null, null) }
}

private fun find(servers: McpServers, query: String): String = McpFindTool(servers).execute(mcpIdentity, mapOf("query" to query)) { false }.output

private val WIKI = listOf(
    tool("ask_wiki_question", "Ask a question about a GitHub repository and get an answer grounded in its DeepWiki."),
    tool("read_wiki_contents", "Read the documentation pages of a GitHub repository's DeepWiki."),
    tool("read_wiki_structure", "List the documentation topics of a GitHub repository's DeepWiki."),
)

fun main() {
    // Three tools, all matched by "*": every name and description reaches the model, with no omission notice.
    val three = find(listing(WIKI), "*")
    for (wiki in WIKI) {
        val name = wiki.get("name").asString
        check("server deepwiki, tool $name: ${wiki.get("description").asString}" in three) { "mcp.tools drops $name: $three" }
    }
    check(!three.contains("not shown") && !three.contains("did not match")) { "a complete listing carries no omission notice: $three" }
    check(three.length <= ToolText.MODEL_CHARACTERS) { "the three-tool listing fits the model result" }

    // A query that names one tool: the other two did not match, and the reply says so instead of hiding them.
    val narrowed = find(listing(WIKI), "question")
    check("tool ask_wiki_question" in narrowed) { narrowed }
    check("2 tools did not match" in narrowed) { "the two unmatched tools are named: $narrowed" }

    // Thirty tools: at most eight are listed, the first by name within each score, and the rest are named.
    val many = (0 until 30).reversed().map { tool("tool-%02d".format(it), "Tool number $it of the server") }
    val capped = find(listing(many), "*")
    check((0 until 8).all { "tool tool-%02d:".format(it) in capped }) { "the first eight by name are listed: $capped" }
    check("tool tool-08:" !in capped) { "no ninth tool is listed: $capped" }
    check("22 more matching tools not shown" in capped) { "the cap is named with its count: $capped" }
    check(capped.length <= ToolText.MODEL_CHARACTERS) { "the capped listing fits the model result" }

    // Paged listing: tools from every page are considered, so a tool on page two is not lost.
    val paged = find(listing(WIKI, pageSize = 1), "*")
    check(WIKI.all { "tool ${it.get("name").asString}:" in paged }) { "tools on later pages are listed: $paged" }

    // Arguments: twelve are shown, the rest are named rather than silently dropped.
    val wide = tool("wide", "A tool with many arguments", (1..15).associate { "arg$it" to "Argument $it" })
    val wideOut = find(listing(listOf(wide)), "*")
    check("3 more arguments not shown" in wideOut && "arg12" in wideOut && "arg13" !in wideOut) { "arguments beyond twelve are named: $wideOut" }

    println("MCP tool listing checks passed: three tools all listed with descriptions, unmatched and capped tools named, paged and deterministic order, argument cap named")
}
