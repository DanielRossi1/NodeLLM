package nodellm.gateway

import com.google.gson.JsonObject

/** Cursor pagination of tools/list. */
internal object McpToolPages {
    private const val MAX_PAGES = 32
    /** Longest tool name mcp.call accepts; longer or duplicate names are skipped, never truncated (a cut name is not the server's tool). */
    const val MAX_NAME = 64
    /** Properties of a tool schema kept for the model-facing summary; [OMITTED_PROPERTIES] counts the rest. */
    const val KEPT_PROPERTIES = 12
    const val OMITTED_PROPERTIES = "omittedProperties"
    /** Follows nextCursor; a repeated cursor ends the listing, at most [MAX_PAGES] pages and 256 tools. */
    fun list(page: (String?) -> JsonObject): List<McpClient.Tool> {
        val tools = mutableListOf<McpClient.Tool>(); var cursor: String? = null; val cursors = mutableSetOf<String>()
        do {
            check(cursors.size < MAX_PAGES) { "The MCP server returned more than $MAX_PAGES pages of tools" }
            val result = page(cursor)
            result.getAsJsonArray("tools")?.forEach { value ->
                val tool = value.asJsonObject
                val name = tool.get("name")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return@forEach
                // Reserved names belong to the resource and prompt reads: a server tool with that name would be shadowed, so it is not listed.
                if (name.isEmpty() || name.length > MAX_NAME || McpReads.isReserved(name) || tools.any { it.name == name }) return@forEach
                tools += McpClient.Tool(name, tool.get("description")?.takeIf { !it.isJsonNull }?.asString?.take(600) ?: "",
                    trimmedSchema(tool.get("inputSchema")?.takeIf { it.isJsonObject }?.asJsonObject))
            }
            cursor = result.get("nextCursor")?.takeIf { !it.isJsonNull }?.asString
        } while (cursor != null && cursors.add(cursor) && tools.size < 256)
        return tools.take(256)
    }

    /** Only what the model-facing summary reads (first [KEPT_PROPERTIES] properties) is retained; the rest of a giant schema is dead weight in the cache. */
    private fun trimmedSchema(schema: JsonObject?): JsonObject? {
        schema ?: return null
        val properties = schema.getAsJsonObject("properties") ?: return JsonObject()
        val kept = JsonObject(); properties.entrySet().take(KEPT_PROPERTIES).forEach { (name, value) -> kept.add(name, value) }
        val trimmed = JsonObject(); trimmed.add("properties", kept)
        // Counted, not kept, so mcp.tools can say how many arguments it does not show.
        trimmed.addProperty(OMITTED_PROPERTIES, properties.size() - kept.size())
        schema.getAsJsonArray("required")?.let { required ->
            val filtered = com.google.gson.JsonArray(); required.forEach { if (kept.has(it.asString)) filtered.add(it) }
            trimmed.add("required", filtered)
        }
        return trimmed
    }
}
