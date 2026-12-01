package nodellm.gateway

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.HttpURLConnection
import java.net.URI

/**
 * Minimal MCP client over Streamable HTTP (JSON-RPC 2.0): initialize, tools/list and tools/call. Responses may be
 * JSON or an SSE stream; redirects are never followed, bodies are bounded, and only master-configured URLs are used.
 */
/** What the registry needs from a server: its tools and a call. [McpClient] is the HTTP implementation. */
interface McpConnection { fun tools(): List<McpClient.Tool>; fun call(name: String, arguments: JsonObject): Pair<String, Boolean> }

class McpClient(private val url: String, private val token: String?, private val timeoutMillis: Int = 30_000) : McpConnection {
    private var session: String? = null
    private var protocol = PROTOCOL
    private var nextId = 1
    /** Set only after notifications/initialized succeeds; a failed handshake is retried by the next call. */
    private var initialized = false

    data class Tool(val name: String, val description: String, val schema: JsonObject?)

    override fun tools(): List<Tool> {
        initialize()
        return pages { cursor -> request("tools/list", JsonObject().apply { cursor?.let { addProperty("cursor", it) } }) }
    }

    /** Text of the tool's content blocks; non-text blocks are summarised, never interpreted. */
    override fun call(name: String, arguments: JsonObject): Pair<String, Boolean> {
        initialize()
        val result = request("tools/call", JsonObject().apply { addProperty("name", name); add("arguments", arguments) })
        val text = result.getAsJsonArray("content")?.joinToString("\n") { block ->
            val item = block.asJsonObject
            if (item.get("type")?.asString == "text") item.get("text").asString else "[${item.get("type")?.asString ?: "content"} omitted]"
        } ?: result.get("structuredContent")?.toString() ?: ""
        return text to (result.get("isError")?.asBoolean == true)
    }

    /** A failed handshake leaves the session and protocol as they were, so the next call starts it again from scratch. */
    private fun initialize() {
        if (initialized) return
        val previousSession = session; val previousProtocol = protocol
        try {
            val result = request("initialize", JsonObject().apply {
                addProperty("protocolVersion", PROTOCOL); add("capabilities", JsonObject())
                add("clientInfo", JsonObject().apply { addProperty("name", "NodeLLM"); addProperty("version", "0.1") })
            })
            result.get("protocolVersion")?.asString?.let { protocol = it }
            post(JsonObject().apply { addProperty("jsonrpc", "2.0"); addProperty("method", "notifications/initialized") }, expectReply = false)
            initialized = true
        } catch (failure: Exception) {
            session = previousSession; protocol = previousProtocol
            throw failure
        }
    }

    private fun request(method: String, params: JsonObject): JsonObject {
        val id = nextId++
        val message = JsonObject().apply { addProperty("jsonrpc", "2.0"); addProperty("id", id); addProperty("method", method); add("params", params) }
        val reply = post(message, expectReply = true) ?: error("The MCP server sent no reply to $method")
        reply.get("error")?.takeIf { it.isJsonObject }?.asJsonObject?.let { error("MCP error: ${it.get("message")?.asString?.take(300) ?: "unknown"}") }
        return reply.getAsJsonObject("result") ?: error("The MCP server sent no result for $method")
    }

    private fun post(message: JsonObject, expectReply: Boolean): JsonObject? {
        val endpoint = validated(url)
        if (token != null) requireBearerTransport(endpoint)
        val connection = (endpoint.toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true; instanceFollowRedirects = false; connectTimeout = 10_000; readTimeout = timeoutMillis
            setRequestProperty("Content-Type", "application/json"); setRequestProperty("Accept", "application/json, text/event-stream")
            setRequestProperty("MCP-Protocol-Version", protocol)
            session?.let { setRequestProperty("Mcp-Session-Id", it) }; token?.let { setRequestProperty("Authorization", "Bearer $it") }
        }
        try {
            connection.outputStream.use { it.write(message.toString().toByteArray()) }
            val status = connection.responseCode
            connection.getHeaderField("Mcp-Session-Id")?.takeIf { it.length <= 256 }?.let { session = it }
            if (!expectReply) { check(status in 200..299) { "MCP server answered HTTP $status" }; return null }
            check(status in 200..299) { if (status == 401 || status == 403) "The MCP server refused the credentials (HTTP $status)" else "MCP server answered HTTP $status" }
            val id = message.get("id").asInt
            return connection.inputStream.use { input ->
                if ((connection.contentType ?: "").startsWith("text/event-stream")) reply(input, id) else reply(JsonParser.parseString(bounded(input).decodeToString()), id)
            }
        } finally { connection.disconnect() }
    }

    companion object {
        const val PROTOCOL = "2025-06-18"
        internal const val MAX_BYTES = 1 shl 20
        private const val MAX_PAGES = 32
        /** Follows nextCursor; a repeated cursor ends the listing, at most [MAX_PAGES] pages and 256 tools. */
        internal fun pages(page: (String?) -> JsonObject): List<Tool> {
            val tools = mutableListOf<Tool>(); var cursor: String? = null; val cursors = mutableSetOf<String>()
            do {
                check(cursors.size < MAX_PAGES) { "The MCP server returned more than $MAX_PAGES pages of tools" }
                val result = page(cursor)
                result.getAsJsonArray("tools")?.forEach { value ->
                    val tool = value.asJsonObject
                    tools += Tool(tool.get("name").asString.take(64), tool.get("description")?.takeIf { !it.isJsonNull }?.asString?.take(600) ?: "",
                        tool.get("inputSchema")?.takeIf { it.isJsonObject }?.asJsonObject)
                }
                cursor = result.get("nextCursor")?.takeIf { !it.isJsonNull }?.asString
            } while (cursor != null && cursors.add(cursor) && tools.size < 256)
            return tools.take(256)
        }
        /** The JSON-RPC reply with [id] in a message or batch, or null. */
        internal fun reply(element: JsonElement?, id: Int): JsonObject? = (if (element?.isJsonArray == true) element.asJsonArray.toList() else listOfNotNull(element))
            .filter { it.isJsonObject }.map { it.asJsonObject }.firstOrNull { it.get("id")?.takeIf { value -> !value.isJsonNull }?.asInt == id }
        /** Reads SSE events until the reply with [id]: a server may keep the stream open after answering. Bounded to [MAX_BYTES]. */
        internal fun reply(input: java.io.InputStream, id: Int): JsonObject? {
            // The byte budget sits below the reader, so an endless line fails at 1 MiB instead of growing in memory.
            val limited = object : java.io.FilterInputStream(input) {
                var left = MAX_BYTES.toLong()
                override fun read(): Int = super.read().also { if (it >= 0) spend(1) }
                override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) spend(it) }
                fun spend(n: Int) { left -= n; check(left >= 0) { "MCP reply exceeds 1 MiB" } }
            }
            val reader = limited.bufferedReader(Charsets.UTF_8); val data = StringBuilder()
            while (true) {
                val line = reader.readLine()
                if (line == null || line.isEmpty()) {
                    if (data.isNotBlank()) reply(runCatching { JsonParser.parseString(data.toString()) }.getOrNull(), id)?.let { return it }
                    data.setLength(0); if (line == null) return null
                } else if (line.startsWith("data:")) { if (data.isNotEmpty()) data.append('\n'); data.append(line.removePrefix("data:").trimStart()) }
            }
        }
        /** Whole body up to [MAX_BYTES]; InputStream.readNBytes needs API 33, the app supports API 26. */
        internal fun bounded(input: java.io.InputStream): ByteArray {
            val output = java.io.ByteArrayOutputStream(); val buffer = ByteArray(8192)
            while (true) { val n = input.read(buffer); if (n < 0) return output.toByteArray(); check(output.size() + n <= MAX_BYTES) { "MCP reply exceeds 1 MiB" }; output.write(buffer, 0, n) }
        }
        private val loopbackLiteral = Regex("127\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}")
        /** A bearer token travels only over https, or to loopback for local tests: plain http on a LAN would expose it. */
        internal fun requireBearerTransport(endpoint: URI) {
            val host = endpoint.host.orEmpty().lowercase()
            val loopback = host == "localhost" || host == "[::1]" || host.matches(loopbackLiteral)
            require(endpoint.scheme == "https" || loopback) {
                "The MCP token is sent only over https. Use an https:// endpoint, or localhost for a local test server." }
        }
        /** Master-entered endpoint: http(s) only, no credentials in the URL, no fragments. */
        fun validated(value: String): URI {
            val uri = URI(value.trim())
            require(uri.scheme in setOf("https", "http") && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.fragment == null) {
                "Use an http(s) MCP endpoint URL without credentials" }
            return uri
        }
    }
}
