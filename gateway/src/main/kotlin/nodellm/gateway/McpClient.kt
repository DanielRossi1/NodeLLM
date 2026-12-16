package nodellm.gateway

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.io.InputStream

/** What the registry needs from a server: its tools and a call. [McpClient] is the HTTP implementation. */
interface McpConnection : AutoCloseable {
    fun tools(): List<McpClient.Tool>; fun call(name: String, arguments: JsonObject): Pair<String, Boolean>
    fun resources(): List<McpClient.Resource> = emptyList(); fun prompts(): List<McpClient.Prompt> = emptyList()
    fun readResource(uri: String): String = error("Resources are not supported by this MCP server"); fun getPrompt(name: String, arguments: Map<String, String>): String = error("Prompts are not supported by this MCP server")
    /** Ends the server session, if any; the default has nothing to release. */
    override fun close() {}
}

/**
 * Minimal MCP client over Streamable HTTP (JSON-RPC 2.0): initialize, tools/list and tools/call. Responses may be
 * JSON or an SSE stream; redirects are never followed, bodies are bounded, and only master-configured URLs are used.
 */
class McpClient(
    private val url: String,
    private val token: String?,
    private val timeoutMillis: Int = 30_000,
    private val transport: McpTransport = HttpMcpTransport,
) : McpConnection {
    private var session: String? = null
    private var protocol = PROTOCOL
    private var nextId = 1
    /** Set only after notifications/initialized succeeds; a failed handshake is retried by the next call. */
    private var initialized = false

    data class Tool(val name: String, val description: String, val schema: JsonObject?); data class Prompt(val name: String, val description: String)
    data class Resource(val uri: String, val name: String, val description: String, val mimeType: String)

    override fun tools(): List<Tool> = withSession {
        McpToolPages.list { cursor -> request("tools/list", JsonObject().apply { cursor?.let { addProperty("cursor", it) } }) }
    }

    override fun resources(): List<Resource> = withSession { parseResources(request("resources/list", JsonObject())) }
    override fun readResource(uri: String): String = withSession { resourceText(request("resources/read", JsonObject().apply { addProperty("uri", uri) })) }
    override fun prompts(): List<Prompt> = withSession { parsePrompts(request("prompts/list", JsonObject())) }
    override fun getPrompt(name: String, arguments: Map<String, String>): String = withSession {
        val args = JsonObject().apply { arguments.forEach { (key, value) -> addProperty(key, value) } }
        promptText(request("prompts/get", JsonObject().apply { addProperty("name", name); add("arguments", args) }))
    }

    /** Text of the tool's content blocks; non-text blocks are summarised, never interpreted. */
    override fun call(name: String, arguments: JsonObject): Pair<String, Boolean> {
        val result = withSession { request("tools/call", JsonObject().apply { addProperty("name", name); add("arguments", arguments) }) }
        val text = result.getAsJsonArray("content")?.joinToString("\n") { val item = it.asJsonObject; if (item.get("type")?.asString == "text") item.get("text").asString else "[${item.get("type")?.asString ?: "content"} omitted]" } ?: result.get("structuredContent")?.toString() ?: ""
        return text to (result.get("isError")?.asBoolean == true)
    }

    private class SessionExpired : IllegalStateException("The MCP session expired and could not be restarted")

    /** A 404 on a request that carried a session id means the server dropped it (spec 2025-06-18): start a new session and retry once. */
    private fun <T> withSession(block: () -> T): T { initialize(); return try { block() } catch (_: SessionExpired) { initialize(); block() } }

    /** Best-effort DELETE of the session (a server may answer 405: sessions are then left to expire). */
    override fun close() {
        val id = session ?: return; session = null; initialized = false
        runCatching {
            val endpoint = McpEndpoint.validated(url); if (token != null) McpEndpoint.requireBearerTransport(endpoint)
            val headers = authorizedHeaders(id)
            transport.exchange(McpHttpRequest("DELETE", endpoint.toString(), headers, null, connectTimeoutMillis = 3_000, readTimeoutMillis = 3_000)).close()
        }
    }

    /** Headers every request carries: the protocol version, the session id when there is one, and the bearer token. */
    private fun authorizedHeaders(sessionId: String?): MutableMap<String, String> = linkedMapOf("MCP-Protocol-Version" to protocol).apply {
        sessionId?.let { put("Mcp-Session-Id", it) }
        token?.let { put("Authorization", "Bearer $it") }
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
            result.get("protocolVersion")?.asString?.let { protocol = it }; post(JsonObject().apply { addProperty("jsonrpc", "2.0"); addProperty("method", "notifications/initialized") }, expectReply = false); initialized = true
        } catch (failure: Exception) {
            session = previousSession; protocol = previousProtocol
            throw failure
        }
    }

    private fun request(method: String, params: JsonObject): JsonObject {
        val id = nextId++; val message = JsonObject().apply { addProperty("jsonrpc", "2.0"); addProperty("id", id); addProperty("method", method); add("params", params) }
        val reply = post(message, expectReply = true) ?: error("The MCP server sent no reply to $method")
        reply.get("error")?.takeIf { it.isJsonObject }?.asJsonObject?.let { error("MCP error: ${it.get("message")?.asString?.take(300) ?: "unknown"}") }
        return reply.getAsJsonObject("result") ?: error("The MCP server sent no result for $method")
    }

    private fun post(message: JsonObject, expectReply: Boolean): JsonObject? {
        val endpoint = McpEndpoint.validated(url)
        if (token != null) McpEndpoint.requireBearerTransport(endpoint)
        val sent = session
        val headers = authorizedHeaders(sent).apply { put("Content-Type", "application/json"); put("Accept", "application/json, text/event-stream") }
        val request = McpHttpRequest("POST", endpoint.toString(), headers, message.toString().toByteArray(), connectTimeoutMillis = 10_000, readTimeoutMillis = timeoutMillis)
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        return transport.exchange(request).use { response ->
            val status = response.status
            if (status == 404 && sent != null) { session = null; initialized = false; throw SessionExpired() }
            response.header("Mcp-Session-Id")?.takeIf { it.length <= 256 }?.let { session = it }
            if (!expectReply) { check(status in 200..299) { "MCP server answered HTTP $status" }; null } else {
                check(status in 200..299) { if (status == 401 || status == 403) "The MCP server refused the credentials (HTTP $status)" else "MCP server answered HTTP $status" }
                val id = message.get("id").asInt
                val input = response.body
                if ((response.header("Content-Type") ?: "").startsWith("text/event-stream")) reply(input, id, deadline) else reply(StrictJson.parse(bounded(input, deadline).decodeToString()), id)
            }
        }
    }

    companion object {
        const val PROTOCOL = "2025-06-18"
        internal const val MAX_BYTES = McpBoundedInput.MAX_BYTES
        /** Text of a resources/read result; binary contents are summarised by MIME type, never decoded. */
        internal fun resourceText(result: JsonObject): String = result.getAsJsonArray("contents")?.joinToString("\n") { val item = it.asJsonObject; if (item.get("type")?.asString == "text" || item.has("text")) item.get("text")?.asString ?: "" else "[${item.get("mimeType")?.asString ?: "binary"} resource omitted]" } ?: ""
        /** Text of a prompts/get result; non-text content is summarised. */
        internal fun promptText(result: JsonObject): String = result.getAsJsonArray("messages")?.joinToString("\n") { val content = it.asJsonObject.getAsJsonObject("content"); if (content?.get("type")?.asString == "text") content.get("text").asString else "[prompt content omitted]" } ?: ""
        internal fun parseResources(result: JsonObject): List<Resource> = result.getAsJsonArray("resources")?.take(256)?.mapNotNull { item ->
            val entry = item.takeIf { it.isJsonObject }?.asJsonObject; val uri = entry?.text("uri")?.takeIf { it.isNotBlank() }; if (entry == null || uri == null) null else Resource(uri, entry.text("name").ifBlank { uri }, entry.text("description"), entry.text("mimeType"))
        } ?: emptyList()
        internal fun parsePrompts(result: JsonObject): List<Prompt> = result.getAsJsonArray("prompts")?.take(256)?.mapNotNull { item ->
            val entry = item.takeIf { it.isJsonObject }?.asJsonObject; val name = entry?.text("name").orEmpty(); if (entry == null || name.isBlank()) null else Prompt(name, entry.text("description"))
        } ?: emptyList()
        private fun JsonObject.text(key: String): String = get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: ""
        /** The JSON-RPC reply with [id] in a message or batch, or null. */
        internal fun reply(element: JsonElement?, id: Int): JsonObject? = (if (element?.isJsonArray == true) element.asJsonArray.toList() else listOfNotNull(element))
            .filter { it.isJsonObject }.map { it.asJsonObject }.firstOrNull { it.get("id")?.takeIf { value -> !value.isJsonNull }?.asInt == id }
        /** Reads SSE events until the reply with [id]: a server may keep the stream open after answering. Bounded to [MAX_BYTES]. */
        internal fun reply(input: InputStream, id: Int, deadlineNanos: Long = Long.MAX_VALUE): JsonObject? {
            val reader = McpBoundedInput(input, deadlineNanos).bufferedReader(Charsets.UTF_8); val data = StringBuilder()
            while (true) {
                val line = reader.readLine()
                if (line == null || line.isEmpty()) {
                    if (data.isNotBlank()) reply(runCatching { StrictJson.parse(data.toString()) }.getOrNull(), id)?.let { return it }
                    data.setLength(0); if (line == null) return null
                } else if (line.startsWith("data:")) { if (data.isNotEmpty()) data.append('\n'); data.append(line.removePrefix("data:").trimStart()) }
            }
        }
        /** Whole body up to [MAX_BYTES]; InputStream.readNBytes needs API 33, the app supports API 26. */
        internal fun bounded(input: InputStream, deadlineNanos: Long = Long.MAX_VALUE): ByteArray = McpBoundedInput(input, deadlineNanos).readBytes()
    }
}
