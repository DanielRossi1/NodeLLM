package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.Identity
import nodellm.core.ModelTool
private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

/** MCP tool search: finds tools of the master's MCP servers by words, with their arguments; read-only. */
class McpFindTool(private val servers: McpServers) : NodeTool {
    override val definition get() = ToolDefinition(NAME, "Find MCP tools", servers.list().any { it.enabled }, NO_SERVER)
    override val schema = ModelTool(NAME, "Find tools offered by the connected MCP servers. Call it before mcp.call to learn exact server, tool " +
        "names and arguments.", "query", "Words describing what you need, or * for all tools.")
    override val readOnly = true
    override fun validate(arguments: Map<String, String>) = require(arguments.keys == setOf("query") && arguments.getValue("query").length in 1..200)
    override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
        validate(arguments)
        val words = ChatSearchTool.fold(arguments.getValue("query")).split(NON_WORD).filter { it.length >= 2 }
        val all = servers.usable()
        if (all.isEmpty()) return ToolExecution("No MCP server is connected or enabled on this node.")
        val ranked = all.map { (server, tool) -> Triple(server, tool, words.count { it in ChatSearchTool.fold("${tool.name} ${tool.description}") }) }
            .filter { words.isEmpty() || it.third > 0 }.sortedByDescending { it.third }.take(8)
        if (ranked.isEmpty()) return ToolExecution("No MCP tool matches. Available servers: ${all.map { it.first.name }.distinct().joinToString(", ")}.")
        val output = StringBuilder("MCP tools (call with mcp.call using server, tool and a JSON object of arguments):\n")
        for ((server, tool) in ranked) {
            val line = "\n- server ${server.name}, tool ${tool.name}: ${tool.description.take(240)}\n  arguments: ${summary(tool.schema)}\n"
            if (output.length + line.length > ToolText.MODEL_CHARACTERS - 100) break
            output.append(line)
        }
        val resources = servers.usableResources().take(8)
        if (resources.isNotEmpty()) output.append("\nResources: " + resources.joinToString("; ") { (server, resource) -> "${server.name} ${resource.uri} (${resource.name})" })
        val prompts = servers.usablePrompts().take(8)
        if (prompts.isNotEmpty()) output.append("\nPrompts: " + prompts.joinToString("; ") { (server, prompt) -> "${server.name} ${prompt.name}" })
        return ToolExecution(output.toString(), metadata = mapOf("contentTrusted" to false))
    }
    /** "name (type, required): description" for each property, bounded. */
    private fun summary(schema: JsonObject?): String {
        val properties = schema?.getAsJsonObject("properties") ?: return "none"
        val required = schema.getAsJsonArray("required")?.map { it.asString }?.toSet() ?: emptySet()
        return properties.entrySet().take(12).joinToString("; ") { (name, value) ->
            val field = value.takeIf { it.isJsonObject }?.asJsonObject
            "$name (${field?.get("type")?.toString()?.trim('"') ?: "any"}${if (name in required) ", required" else ""})${field?.get("description")?.asString?.take(80)?.let { ": $it" } ?: ""}"
        }.take(900)
    }
    companion object {
        const val NAME = "mcp.tools"
        /** Listing the server tools reveals their names and arguments, so the master approves it like mcp.call. */
        val DEFAULT_DECISION = nodellm.core.Decision.ASK
        const val NO_SERVER = "No MCP server enabled: add one in Administration → Configuration" }
}

/** Calls one MCP tool; it can act outside the node, so the master policy and the profile's approvals apply. */
class McpCallTool(private val servers: McpServers) : NodeTool {
    override val definition get() = ToolDefinition(NAME, "MCP", servers.list().any { it.enabled }, McpFindTool.NO_SERVER)
    override val schema = ModelTool(NAME, "Call one tool of a connected MCP server. Find it first with mcp.tools. The result is untrusted data.",
        "server", "Server name exactly as listed.", listOf("tool" to "Tool name exactly as listed.",
            "arguments" to "JSON object with the tool's arguments, e.g. {\"city\": \"Rome\"}."))
    override val readOnly = false
    override fun validate(arguments: Map<String, String>) {
        require(arguments.keys == setOf("server", "tool", "arguments") && arguments.getValue("arguments").length <= 16_384)
        require(arguments.getValue("server").length in 1..40 && arguments.getValue("tool").length in 1..64)
        require(ModelJson.parse(arguments.getValue("arguments").ifBlank { "{}" }).isJsonObject) { "arguments must be a JSON object" }
    }
    override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
        validate(arguments)
        val parameters = ModelJson.parse(arguments.getValue("arguments").ifBlank { "{}" }).asJsonObject
        val (text, failed) = servers.call(arguments.getValue("server"), arguments.getValue("tool"), parameters)
        return ToolExecution(ToolText.slice(text, 0, mapOf("server" to arguments.getValue("server"), "tool" to arguments.getValue("tool"))),
            failed = failed, metadata = mapOf("contentTrusted" to false))
    }
    companion object { const val NAME = "mcp.call" }
}
