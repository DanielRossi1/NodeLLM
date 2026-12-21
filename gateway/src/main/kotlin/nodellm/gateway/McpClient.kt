package nodellm.gateway

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.io.InputStream

/** What the registry needs from a server: its tools and a call. [McpClient] is the HTTP implementation. */
interface McpConnection : AutoCloseable {
    fun tools(): List<McpClient.Tool>; fun call(name: String, arguments: JsonObject): Pair<String, Boolean>
    /** [call] with the pictures of the result; a connection that never produces pictures needs no override. */
    fun callWithImages(name: String, arguments: JsonObject): McpToolResult = call(name, arguments).let { (text, failed) -> McpToolResult(text, failed) }
    /** [callWithImages] that [abort] can cancel from another thread; a connection with nothing to interrupt ignores it. */
    fun callWithImages(name: String, arguments: JsonObject, abort: McpAbort?): McpToolResult = callWithImages(name, arguments)
    fun resources(): List<McpClient.Resource> = emptyList(); fun prompts(): List<McpClient.Prompt> = emptyList()
    fun readResource(uri: String): String = error("Resources are not supported by this MCP server"); fun getPrompt(name: String, arguments: Map<String, String>): String = error("Prompts are not supported by this MCP server")
    /** Ends the server session, if any; the default has nothing to release. */
    override fun close() {}
}

/** The result of one tool call: its text, whether it failed, and the pictures it returned (validated, at most [ToolImage.MAXIMUM_PER_RESULT]). */
data class McpToolResult(val text: String, val failed: Boolean, val images: List<ToolImage> = emptyList())

/**
 * Minimal MCP client over Streamable HTTP (JSON-RPC 2.0): initialize, tools/list and tools/call. Responses may be
 * JSON or an SSE stream; redirects are never followed, bodies are bounded, and only master-configured URLs are used.
 */
class McpClient(
    private val url: String,
    private val token: String?,
    private val timeoutMillis: Int = 30_000,
    private val transport: McpTransport = HttpMcpTransport(),
    /** The master's trust setting for this server; every request carries it to the transport. */
    private val tls: TlsTrust = TlsTrust.SYSTEM,
    /** The longest one tool call may take in all its stages; the sum of the stage timeouts would be far longer. */
    private val overallMillis: Long = timeoutMillis + CONNECT_MILLIS.toLong(),
) : McpConnection {
    private var session: String? = null
    private var protocol = PROTOCOL
    private var nextId = 1
    /** Set only after notifications/initialized succeeds; a failed handshake is retried by the next call. */
    private var initialized = false
    /** The moment one call must be over, counting its handshake, its retry after an expired session and its reply; set by [callWithImages]. */
    private var callDeadlineNanos: Long? = null
    private var callAbort: McpAbort? = null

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

    /** Text of the tool's content blocks; resources and other non-text blocks are summarised, never interpreted. */
    override fun call(name: String, arguments: JsonObject): Pair<String, Boolean> = callWithImages(name, arguments).let { it.text to it.failed }

    /**
     * As [call]; `image` blocks become validated [ToolImage]s, and one that is refused is named in the text with the reason.
     * The reply may carry pictures up to [MAX_CALL_BYTES]; its text alone is still limited to [MAX_BYTES].
     */
    override fun callWithImages(name: String, arguments: JsonObject): McpToolResult = callWithImages(name, arguments, null)

    /** As above, within [overallMillis] for the whole call; cancelling [abort] closes the connection in use and ends the call. */
    override fun callWithImages(name: String, arguments: JsonObject, abort: McpAbort?): McpToolResult {
        callDeadlineNanos = System.nanoTime() + overallMillis * 1_000_000L; callAbort = abort
        try { return invoke(name, arguments) } catch (failure: Exception) {
            // The closed connection surfaces as whatever the socket threw; the caller asked for this, so it says so.
            throw if (abort?.isCancelled == true && failure !is McpCallCancelled) McpCallCancelled().apply { initCause(failure) } else failure
        } finally { callDeadlineNanos = null; callAbort = null }
    }

    private fun invoke(name: String, arguments: JsonObject): McpToolResult {
        val result = withSession { request("tools/call", JsonObject().apply { addProperty("name", name); add("arguments", arguments) }, MAX_CALL_BYTES) }
        val images = mutableListOf<ToolImage>()
        val text = result.getAsJsonArray("content")?.joinToString("\n") { block(it.asJsonObject, images) } ?: result.get("structuredContent")?.toString() ?: ""
        check(McpBoundedInput.utf8Length(text) <= MAX_BYTES) { "MCP reply exceeds ${McpBoundedInput.limitText(MAX_BYTES.toLong())}" }
        return McpToolResult(text, result.get("isError")?.asBoolean == true, images)
    }

    private fun block(item: JsonObject, images: MutableList<ToolImage>): String = when (val type = item.get("type")?.asString) {
        "text" -> item.get("text").asString
        "image" -> image(item, images)
        else -> "[${type ?: "content"} omitted]"
    }

    private fun image(item: JsonObject, images: MutableList<ToolImage>): String {
        if (images.size >= ToolImage.MAXIMUM_PER_RESULT) return "[image omitted: more than ${ToolImage.MAXIMUM_PER_RESULT} images in one result]"
        return try {
            images += ToolImage.fromBase64(item.get("data")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty(), item.get("mimeType")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty())
            "[image ${images.size} returned]"
        } catch (refused: IllegalArgumentException) { "[image omitted: ${refused.message}]" }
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
            transport.exchange(McpHttpRequest("DELETE", endpoint.toString(), headers, null, connectTimeoutMillis = 3_000, readTimeoutMillis = 3_000, tls = tls)).close()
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

    private fun request(method: String, params: JsonObject, limitBytes: Int = MAX_BYTES): JsonObject {
        val id = nextId++; val message = JsonObject().apply { addProperty("jsonrpc", "2.0"); addProperty("id", id); addProperty("method", method); add("params", params) }
        val reply = post(message, expectReply = true, limitBytes = limitBytes) ?: error("The MCP server sent no reply to $method")
        reply.get("error")?.takeIf { it.isJsonObject }?.asJsonObject?.let { error("MCP error: ${it.get("message")?.asString?.take(300) ?: "unknown"}") }
        return reply.getAsJsonObject("result") ?: error("The MCP server sent no result for $method")
    }

    private fun post(message: JsonObject, expectReply: Boolean, limitBytes: Int = MAX_BYTES): JsonObject? {
        val endpoint = McpEndpoint.validated(url)
        if (token != null) McpEndpoint.requireBearerTransport(endpoint)
        val sent = session
        val headers = authorizedHeaders(sent).apply { put("Content-Type", "application/json"); put("Accept", "application/json, text/event-stream") }
        // No stage may run past the call's overall deadline: each timeout is cut to what is left of it.
        val now = System.nanoTime()
        val leftMillis = callDeadlineNanos?.let { (it - now) / 1_000_000L } ?: Long.MAX_VALUE
        if (callAbort?.isCancelled == true) throw McpCallCancelled()
        if (leftMillis <= 0) throw McpCallTimeout("The MCP call used up its time limit")
        val request = McpHttpRequest("POST", endpoint.toString(), headers, message.toString().toByteArray(), connectTimeoutMillis = minOf(CONNECT_MILLIS.toLong(), leftMillis).toInt(),
            readTimeoutMillis = minOf(timeoutMillis.toLong(), leftMillis).toInt(), tls = tls, maximumBodyBytes = limitBytes.toLong(), abort = callAbort)
        val stageDeadline = now + timeoutMillis * 1_000_000L
        val deadline = callDeadlineNanos?.takeIf { it - stageDeadline < 0 } ?: stageDeadline
        return transport.exchange(request).use { response ->
            val status = response.status
            if (status == 404 && sent != null) { session = null; initialized = false; throw SessionExpired() }
            // Only a successful answer starts or changes a session: an error page from a proxy or a failing server must not replace a good id.
            if (status in 200..299) response.header("Mcp-Session-Id")?.takeIf { it.length <= 256 }?.let { session = it }
            if (!expectReply) { check(status in 200..299) { "MCP server answered HTTP $status" }; null } else {
                check(status in 200..299) { if (status == 401 || status == 403) "The MCP server refused the credentials (HTTP $status)" else "MCP server answered HTTP $status" }
                val id = message.get("id").asInt
                val input = response.body
                if ((response.header("Content-Type") ?: "").startsWith("text/event-stream")) reply(input, id, deadline, limitBytes.toLong())
                else reply(StrictJson.parse(bounded(input, deadline, limitBytes.toLong())), id)
            }
        }
    }

    companion object {
        const val PROTOCOL = "2025-06-18"
        private const val CONNECT_MILLIS = 10_000
        /** Largest ordinary reply (listings, resources, prompts) and largest text of a tools/call reply: 1 MiB. */
        internal const val MAX_BYTES = McpBoundedInput.TEXT_BYTES
        /** Largest tools/call reply, which may carry pictures; derived from the image limits in [McpBoundedInput]. */
        internal const val MAX_CALL_BYTES = McpBoundedInput.MAX_BYTES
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
        internal fun reply(input: InputStream, id: Int, deadlineNanos: Long = Long.MAX_VALUE, limitBytes: Long = MAX_BYTES.toLong()): JsonObject? {
            val reader = McpBoundedInput(input, limitBytes, deadlineNanos).bufferedReader(Charsets.UTF_8); val data = StringBuilder()
            while (true) {
                val line = reader.readLine()
                if (line == null || line.isEmpty()) {
                    if (data.isNotBlank()) reply(runCatching { StrictJson.parse(data.toString()) }.getOrNull(), id)?.let { return it }
                    data.setLength(0); if (line == null) return null
                } else if (line.startsWith("data:")) { if (data.isNotEmpty()) data.append('\n'); data.append(line.removePrefix("data:").trimStart()) }
            }
        }
        /** Whole body up to [limitBytes]; InputStream.readNBytes needs API 33, the app supports API 26. */
        internal fun bounded(input: InputStream, deadlineNanos: Long = Long.MAX_VALUE, limitBytes: Long = MAX_BYTES.toLong()): ByteArray =
            McpBoundedInput(input, limitBytes, deadlineNanos).readBytes()
    }
}
