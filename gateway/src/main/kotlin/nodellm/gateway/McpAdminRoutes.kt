package nodellm.gateway

import com.google.gson.JsonObject

/**
 * Master-only MCP server management (reached through AdminRoutes, native channel only). Tokens are write-only.
 * [requestPermission] asks the phone to show the Android permission prompt of a service switched on without its permission.
 */
internal class McpAdminRoutes(private val servers: McpServers?,
                              private val requestPermission: (BuiltinService) -> Unit = { throw NodeBusy("Android permissions are requested only on the phone") }) {
    fun handle(method: String, path: String, body: ByteArray): Reply? {
        if (path != "/api/admin/mcp" && !path.startsWith("/api/admin/mcp/")) return null
        val registry = servers ?: return Reply.error(503, "MCP_UNAVAILABLE", "MCP is unavailable on this node.")
        val parts = path.removePrefix("/api/admin/mcp").trim('/').split('/').filter { it.isNotEmpty() }
        return try {
            when {
                parts.isEmpty() && method == "GET" -> Reply.json(200, mapOf("servers" to registry.all().map { view(registry, it) }))
                parts.isEmpty() && method == "POST" -> {
                    val fields = JsonFields(body, setOf("name", "url"), setOf("token", "allowUnencrypted"))
                    Reply.json(201, registry.add(fields.string("name", 40), fields.string("url", 2048), if (fields.has("token")) fields.string("token", 512) else null,
                        allowUnencrypted = flag(fields.data, "allowUnencrypted") ?: false))
                }
                parts.size == 1 && method == "PUT" -> {
                    if (parts[0] != BuiltinTools.SERVER_ID) java.util.UUID.fromString(parts[0])
                    val data = JsonInput.objectFrom(body); require(data.keySet().all { it in setOf("enabled", "disabledTools", "token", "allowUnencrypted") })
                    val enabled = flag(data, "enabled")
                    val disabled = data.get("disabledTools")?.asJsonArray?.map { require(it.isJsonPrimitive && it.asJsonPrimitive.isString); it.asString.take(64) }?.toSet()
                    val token = data.get("token")?.also { require(it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString.length <= 512) }?.asString
                    Reply.json(200, registry.update(parts[0], enabled, disabled, token, flag(data, "allowUnencrypted")))
                }
                parts.size == 3 && parts[0] == BuiltinTools.SERVER_ID && parts[1] == "services" && method == "PUT" -> serviceSwitch(registry, parts[2], body)
                parts.size == 1 && method == "DELETE" -> if (registry.remove(parts[0])) Reply.json(200, mapOf("deleted" to true)) else Reply.error(404, "NOT_FOUND", "MCP server unavailable.")
                parts.size == 2 && parts[1] == "tools" && method == "POST" -> Reply.json(200, mapOf("tools" to registry.tools(parts[0], refresh = true)
                    .map { mapOf("name" to it.name, "description" to it.description) }))
                else -> Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported.")
            }
        } catch (error: NoSuchElementException) { Reply.error(404, "NOT_FOUND", error.message ?: "MCP server unavailable.") }
        catch (error: IllegalArgumentException) { Reply.error(400, "INVALID_MCP", error.message ?: "Invalid MCP settings.") }
        catch (error: NodeBusy) { Reply.error(409, "NODE_BUSY", error.message ?: "The node is busy.") }
        catch (error: Exception) { Reply.error(502, "MCP_UNREACHABLE", "Could not reach the MCP server: ${error.message?.take(200) ?: "connection failed"}") }
    }

    /**
     * One Android service switch. ON without the permission asks the phone and answers 202: the switch changes only when Android
     * answers, and the page reloads on that event. Unknown service names are 404; the body takes only "enabled".
     */
    private fun serviceSwitch(registry: McpServers, wireName: String, body: ByteArray): Reply {
        val service = BuiltinService.named(wireName) ?: return Reply.error(404, "NOT_FOUND", "Unknown built-in service.")
        val data = JsonInput.objectFrom(body); require(data.keySet().all { it == "enabled" })
        val on = flag(data, "enabled") ?: throw IllegalArgumentException("enabled must be true or false")
        if (registry.setBuiltinService(service, on) == SwitchChange.PERMISSION_NEEDED) {
            requestPermission(service)
            return Reply.json(202, mapOf("state" to "permission-requested", "services" to services(registry)))
        }
        return Reply.json(200, mapOf("services" to services(registry)))
    }

    /** The record the master sees: never the token, plus the health state the page shows; the built-in server adds its service switches. */
    private fun view(registry: McpServers, server: McpServers.Server): Map<String, Any?> {
        val status = registry.status(server)
        return mapOf("id" to server.id, "name" to server.name, "url" to server.url, "enabled" to server.enabled,
            "disabledTools" to server.disabledTools.toList(), "hasToken" to server.hasToken, "allowUnencrypted" to server.allowUnencrypted,
            "state" to status.state, "retryInSeconds" to status.retryInSeconds,
            "services" to if (server.id == BuiltinTools.SERVER_ID) services(registry) else emptyList<Map<String, Any?>>())
    }

    private fun services(registry: McpServers): List<Map<String, Any?>> = registry.builtinServices().map { state ->
        mapOf("id" to state.service.wireName, "label" to state.service.label, "description" to state.service.description,
            "enabled" to state.enabled, "permissionGranted" to state.permissionGranted, "requestDenied" to state.requestDenied)
    }

    private fun flag(data: JsonObject, key: String): Boolean? = data.get(key)?.also { require(it.isJsonPrimitive && it.asJsonPrimitive.isBoolean) { "$key must be true or false" } }?.asBoolean
}
