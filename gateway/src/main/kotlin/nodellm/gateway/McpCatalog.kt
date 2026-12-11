package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import nodellm.core.Identity
import nodellm.core.NodeInstructions

/** Built-in MCP resources and prompts over the same ALLOW/bound filtering as tools/list. */
internal object McpCatalog {
    val promptName = "node-assistant"
    fun resources(identity: Identity, broker: ToolBroker): JsonArray = JsonArray().apply {
        add(resource("node://tools", "NodeLLM tools", "Available built-in tools for this key", "application/json"))
        add(resource("node://capabilities", "NodeLLM capabilities", "Runtime capabilities and MCP surfaces", "application/json"))
    }
    fun read(identity: Identity, broker: ToolBroker, uri: String): JsonObject {
        val names = broker.definitions(identity).filter { it["available"] == true && it["policy"] == "ALLOW" && broker.bound(it["id"] as String).isEmpty() }.map { it["id"] as String }
        val text = when (uri) {
            "node://tools" -> ModelJson.write(names)
            "node://capabilities" -> ModelJson.write(mapOf("tools" to names, "mcp" to listOf("tools", "resources", "prompts"), "videoInput" to false))
            else -> throw IllegalArgumentException("Unknown resource: $uri")
        }
        return JsonObject().apply { add("contents", JsonArray().apply { add(JsonObject().apply { addProperty("uri", uri); addProperty("mimeType", "application/json"); addProperty("text", text) }) }) }
    }
    fun prompts(): JsonArray = JsonArray().apply {
        add(JsonObject().apply { addProperty("name", promptName); addProperty("description", "NodeLLM system harness for a compatible assistant"); add("arguments", JsonArray()) })
    }
    fun prompt(name: String): JsonObject {
        require(name == promptName) { "Unknown prompt: $name" }
        return JsonObject().apply { add("messages", JsonArray().apply { add(JsonObject().apply { addProperty("role", "user"); add("content", JsonObject().apply { addProperty("type", "text"); addProperty("text", NodeInstructions.HARNESS) }) }) }) }
    }
    private fun resource(uri: String, name: String, description: String, mime: String) = JsonObject().apply {
        addProperty("uri", uri); addProperty("name", name); addProperty("description", description); addProperty("mimeType", mime)
    }
}
