package nodellm.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import nodellm.core.Decision
import nodellm.core.Identity
import nodellm.core.Role
import nodellm.core.Scopes
import nodellm.core.ToolPolicy

/** Inbound MCP facade: stateless JSON-RPC over the broker, ALLOW non-bound tools only, approvals never bypassed. */
fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val executor = object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = error("platform tool not expected")
    }
    val policy = ToolPolicy(mapOf(ChartTool.NAME to Decision.ALLOW, DiagramTool.NAME to Decision.ASK, ChatSearchTool.NAME to Decision.ALLOW))
    ToolBroker(policy, executor, { true }, nodeTools = listOf(ChartTool, DiagramTool, ChatSearchTool(UserWorkspace()))).use { broker ->
        val routes = McpServerRoutes(broker)
        fun call(body: String): Pair<Int, JsonObject?> {
            val reply = routes.handle(master, "POST", "/mcp", "application/json", body.toByteArray())!!
            return reply.status to runCatching { JsonParser.parseString(reply.body).asJsonObject }.getOrNull()
        }
        fun rpc(method: String, id: String = "1", params: String = "{}") = call("""{"jsonrpc":"2.0","id":$id,"method":"$method","params":$params}""").second!!
        val init = rpc("initialize", params = """{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"checker","version":"1"}}""")
        check(init.getAsJsonObject("result").get("serverInfo").asJsonObject.get("name").asString == "NodeLLM")
        check(init.getAsJsonObject("result").get("protocolVersion").asString == "2025-06-18")
        val oldProtocol = rpc("initialize", params = """{"protocolVersion":"1999-01-01"}""")
        check(oldProtocol.getAsJsonObject("result").get("protocolVersion").asString == "2025-06-18") { "unsupported protocol must not be echoed" }
        val notification = routes.handle(master, "POST", "/mcp", "application/json", """{"jsonrpc":"2.0","method":"notifications/initialized"}""".toByteArray())!!
        check(notification.status == 202 && notification.body.isEmpty()) { "notification must be accepted without a body" }
        check(rpc("ping").getAsJsonObject("result").entrySet().isEmpty())
        val tools = rpc("tools/list").getAsJsonObject("result").getAsJsonArray("tools").map { it.asJsonObject }
        val names = tools.map { it.get("name").asString }
        check("chart.create" in names && "diagram.create" !in names && "chat.search" !in names) { "MCP list must expose ALLOW non-bound tools only: $names" }
        val chartSchema = tools.single { it.get("name").asString == "chart.create" }.getAsJsonObject("inputSchema")
        check(chartSchema.get("properties").asJsonObject.has("data") && chartSchema.getAsJsonArray("required").map { it.asString } == listOf("data"))
        val called = rpc("tools/call", params = """{"name":"chart.create","arguments":{"data":{"type":"bar","title":"Sales","x":["Q1"],"series":[{"name":"S","values":[3]}]}}}""")
        val callResult = called.getAsJsonObject("result")
        check(callResult.get("isError").asBoolean == false && callResult.getAsJsonArray("content")[0].asJsonObject.get("text").asString.startsWith("```chart\n")) { called.toString() }
        val asked = rpc("tools/call", params = """{"name":"diagram.create","arguments":{"data":{"nodes":[{"id":"a"}]}}}""")
        check(asked.getAsJsonObject("error").get("code").asInt == -32602) { "ASK tool must not execute over MCP: $asked" }
        val bound = rpc("tools/call", params = """{"name":"chat.search","arguments":{"query":"x"}}""")
        check(bound.getAsJsonObject("error").get("code").asInt == -32602) { "bound tool must not execute over MCP: $bound" }
        val unknown = rpc("tools/call", params = """{"name":"nope.tool","arguments":{}}""")
        check(unknown.getAsJsonObject("error").get("code").asInt == -32602)
        val invalid = rpc("tools/call", params = """{"name":"chart.create","arguments":{"data":{"type":"pie","x":["A"],"series":[{"values":[-1]}]}}}""")
        check(invalid.getAsJsonObject("error").get("code").asInt == -32602) { "invalid chart data must be refused: $invalid" }
        val missing = call("""{"jsonrpc":"2.0","id":7}""").second!!
        check(missing.getAsJsonObject("error").get("code").asInt == -32600)
        val get = routes.handle(master, "GET", "/mcp", null, ByteArray(0))!!
        check(JsonParser.parseString(get.body).asJsonObject.getAsJsonObject("error").get("code").asInt == -32600)
        val noScope = Identity("reader", "native", Role.USER, emptySet())
        check(routes.handle(noScope, "POST", "/mcp", "application/json", """{"jsonrpc":"2.0","id":1,"method":"ping"}""".toByteArray())!!.status == 403)
    }
    println("MCP server checks passed: initialize/ping/list, ALLOW-only discovery, broker call, ASK/bound/unknown/invalid refused")
}
