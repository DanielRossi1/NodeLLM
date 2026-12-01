package nodellm.gateway

/** Master-only MCP server management (reached through AdminRoutes, native channel only). Tokens are write-only. */
internal class McpAdminRoutes(private val servers: McpServers?) {
    fun handle(method: String, path: String, body: ByteArray): Reply? {
        if (path != "/api/admin/mcp" && !path.startsWith("/api/admin/mcp/")) return null
        val registry = servers ?: return Reply.error(503, "MCP_UNAVAILABLE", "MCP is unavailable on this node.")
        val parts = path.removePrefix("/api/admin/mcp").trim('/').split('/').filter { it.isNotEmpty() }
        return try {
            when {
                parts.isEmpty() && method == "GET" -> Reply.json(200, mapOf("servers" to registry.list()))
                parts.isEmpty() && method == "POST" -> {
                    val fields = JsonFields(body, setOf("name", "url"), setOf("token"))
                    Reply.json(201, registry.add(fields.string("name", 40), fields.string("url", 2048), if (fields.has("token")) fields.string("token", 512) else null))
                }
                parts.size == 1 && method == "PUT" -> {
                    java.util.UUID.fromString(parts[0])
                    val data = JsonInput.objectFrom(body); require(data.keySet().all { it in setOf("enabled", "disabledTools", "token") })
                    val enabled = data.get("enabled")?.also { require(it.isJsonPrimitive && it.asJsonPrimitive.isBoolean) }?.asBoolean
                    val disabled = data.get("disabledTools")?.asJsonArray?.map { require(it.isJsonPrimitive && it.asJsonPrimitive.isString); it.asString.take(64) }?.toSet()
                    val token = data.get("token")?.also { require(it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString.length <= 512) }?.asString
                    Reply.json(200, registry.update(parts[0], enabled, disabled, token))
                }
                parts.size == 1 && method == "DELETE" -> if (registry.remove(parts[0])) Reply.json(200, mapOf("deleted" to true)) else Reply.error(404, "NOT_FOUND", "MCP server unavailable.")
                parts.size == 2 && parts[1] == "tools" && method == "POST" -> Reply.json(200, mapOf("tools" to registry.tools(parts[0], refresh = true)
                    .map { mapOf("name" to it.name, "description" to it.description) }))
                else -> Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported.")
            }
        } catch (error: NoSuchElementException) { Reply.error(404, "NOT_FOUND", error.message ?: "MCP server unavailable.") }
        catch (error: IllegalArgumentException) { Reply.error(400, "INVALID_MCP", error.message ?: "Invalid MCP settings.") }
        catch (error: Exception) { Reply.error(502, "MCP_UNREACHABLE", "Could not reach the MCP server: ${error.message?.take(200) ?: "connection failed"}") }
    }
}
