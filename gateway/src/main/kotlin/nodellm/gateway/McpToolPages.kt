package nodellm.gateway

import com.google.gson.JsonObject

/** Cursor pagination of tools/list. */
internal object McpToolPages {
    private const val MAX_PAGES = 32
    /** Follows nextCursor; a repeated cursor ends the listing, at most [MAX_PAGES] pages and 256 tools. */
    fun list(page: (String?) -> JsonObject): List<McpClient.Tool> {
        val tools = mutableListOf<McpClient.Tool>(); var cursor: String? = null; val cursors = mutableSetOf<String>()
        do {
            check(cursors.size < MAX_PAGES) { "The MCP server returned more than $MAX_PAGES pages of tools" }
            val result = page(cursor)
            result.getAsJsonArray("tools")?.forEach { value ->
                val tool = value.asJsonObject
                tools += McpClient.Tool(tool.get("name").asString.take(64), tool.get("description")?.takeIf { !it.isJsonNull }?.asString?.take(600) ?: "",
                    trimmedSchema(tool.get("inputSchema")?.takeIf { it.isJsonObject }?.asJsonObject))
            }
            cursor = result.get("nextCursor")?.takeIf { !it.isJsonNull }?.asString
        } while (cursor != null && cursors.add(cursor) && tools.size < 256)
        return tools.take(256)
    }

    /** Only what the model-facing summary reads (first 12 properties) is retained; the rest of a giant schema is dead weight in the cache. */
    private fun trimmedSchema(schema: JsonObject?): JsonObject? {
        schema ?: return null
        val properties = schema.getAsJsonObject("properties") ?: return JsonObject()
        val kept = JsonObject(); properties.entrySet().take(12).forEach { (name, value) -> kept.add(name, value) }
        val trimmed = JsonObject(); trimmed.add("properties", kept)
        schema.getAsJsonArray("required")?.let { required ->
            val filtered = com.google.gson.JsonArray(); required.forEach { if (kept.has(it.asString)) filtered.add(it) }
            trimmed.add("required", filtered)
        }
        return trimmed
    }
}
