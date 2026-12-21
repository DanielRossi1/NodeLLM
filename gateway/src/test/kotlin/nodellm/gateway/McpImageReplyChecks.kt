package nodellm.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Base64

private const val MIB = 1 shl 20
private const val SERVER_URL = "https://mcp.example.invalid/mcp"
private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

/** A picture of [size] bytes that the sniffer reads as a PNG: its signature, then filler. Only the size matters to the reply. */
private fun png(size: Int): ByteArray = ByteArray(size) { index -> if (index < PNG_SIGNATURE.size) PNG_SIGNATURE[index] else (index * 31).toByte() }

private fun textBlock(text: String) = """{"type":"text","text":"$text"}"""
private fun imageBlock(bytes: ByteArray) = """{"type":"image","data":"${Base64.getEncoder().encodeToString(bytes)}","mimeType":"image/png"}"""
private fun callReply(id: Int, vararg blocks: String) = """{"jsonrpc":"2.0","id":$id,"result":{"content":[${blocks.joinToString(",")}]}}"""

/** A JSON-RPC reply of [bytes] total, padded with insignificant whitespace, so only the size is under test. */
private fun paddedReply(id: Int, bytes: Int): String = callReply(id).let { base -> base + " ".repeat(bytes - base.length) }

/**
 * An MCP server without sockets: it answers the handshake itself and every other request with [answer], given the method and id.
 * Replies are JSON, the way a streamable-HTTP server answers a plain request.
 */
private class ReplyServer(private val answer: (method: String, id: Int) -> String) : McpTransport {
    override fun exchange(request: McpHttpRequest): McpHttpResponse {
        val message = JsonParser.parseString(request.body!!.decodeToString()).asJsonObject
        val method = message.get("method").asString
        val id = message.get("id")?.asInt ?: 0
        val body = when (method) {
            "initialize" -> """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-06-18"}}"""
            "notifications/initialized" -> ""
            else -> answer(method, id)
        }
        return McpHttpResponse(if (method == "notifications/initialized") 202 else 200, mapOf("content-type" to "application/json"), body.toByteArray().inputStream())
    }
}

private fun client(server: McpTransport) = McpClient(SERVER_URL, null, transport = server)

private fun refusalOf(block: () -> Any?): String = runCatching { block() }.exceptionOrNull()?.message.orEmpty()

/**
 * A tools/call reply may carry the pictures of one result, each up to 4 MiB, so the reply cap is derived from them:
 * a 3 MiB picture is accepted and delivered; the largest legal result is accepted; a reply over the cap or over the text
 * allowance is refused with the size error. Ordinary replies keep their 1 MiB limit.
 */
fun main() {
    // 1. One 3 MiB PNG, as base64 inside the JSON reply: accepted, delivered as a validated picture, text names it.
    val picture = png(3 * MIB)
    val oneImage = client(ReplyServer { method, id -> if (method == "tools/call") callReply(id, textBlock("shot"), imageBlock(picture)) else error("unexpected $method") })
    val delivered = oneImage.callWithImages("snap", JsonObject())
    check(!delivered.failed && delivered.images.size == 1 && delivered.images[0].mime == "image/png" && delivered.images[0].bytes.contentEquals(picture)) {
        "a 3 MiB picture is delivered: ${delivered.images.size} pictures, ${delivered.text}"
    }
    check(delivered.text == "shot\n[image 1 returned]") { "the text names the picture it returned: ${delivered.text}" }

    // 2. The largest legal result: MAXIMUM_PER_RESULT pictures of MAXIMUM_BYTES each fit under the derived cap.
    val largest = png(ToolImage.MAXIMUM_BYTES)
    val fourImages = client(ReplyServer { method, id -> if (method == "tools/call") callReply(id, *Array(ToolImage.MAXIMUM_PER_RESULT) { imageBlock(largest) }) else error("unexpected $method") })
    val four = fourImages.callWithImages("snap", JsonObject())
    check(four.images.size == ToolImage.MAXIMUM_PER_RESULT && four.images.all { it.bytes.size == ToolImage.MAXIMUM_BYTES }) {
        "the maximum result is accepted in full: ${four.images.size} pictures, ${four.text}"
    }

    // 3. A reply over the derived cap is refused with the existing size error, before it is parsed.
    val overCap = client(ReplyServer { _, id -> paddedReply(id, McpClient.MAX_CALL_BYTES + 1) })
    check(refusalOf { overCap.callWithImages("snap", JsonObject()) } == "MCP reply exceeds ${McpBoundedInput.limitText(McpClient.MAX_CALL_BYTES.toLong())}") {
        "a reply over the cap is refused with the size error"
    }

    // 4. The text of a result keeps its own 1 MiB allowance, even though the reply cap is larger.
    val longText = client(ReplyServer { _, id -> callReply(id, textBlock("a".repeat(McpClient.MAX_BYTES + 1))) })
    check(refusalOf { longText.callWithImages("snap", JsonObject()) } == "MCP reply exceeds 1 MiB") { "text over 1 MiB is refused" }
    val exactText = client(ReplyServer { _, id -> callReply(id, textBlock("a".repeat(McpClient.MAX_BYTES))) })
    check(exactText.callWithImages("snap", JsonObject()).text.length == McpClient.MAX_BYTES) { "text of exactly 1 MiB is accepted" }

    // 5. Ordinary replies (listings) stay at 1 MiB: a 2 MiB tools/list reply is refused.
    val listing = client(ReplyServer { _, id -> paddedReply(id, 2 * MIB) })
    check(refusalOf { listing.tools() } == "MCP reply exceeds 1 MiB") { "an ordinary reply keeps the 1 MiB limit" }

    // 6. The direct HTTP adapter enforces the limit the request carries: 3 MiB passes only when the request allows it.
    val bodyServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    val threeMiB = png(3 * MIB)
    bodyServer.createContext("/picture") { exchange ->
        exchange.requestBody.readBytes()
        exchange.sendResponseHeaders(200, threeMiB.size.toLong()); exchange.responseBody.use { it.write(threeMiB) }
    }
    bodyServer.start()
    try {
        val transport = HttpMcpTransport(network = object : McpNetworkPort by nodellm.android.JavaMcpNetwork {
            override fun lookup(host: String): List<String> = listOf("127.0.0.1")
        })
        val url = "http://never-resolvable.invalid:${bodyServer.address.port}/picture"
        fun fetch(limit: Long?): Int? = runCatching {
            transport.exchange(McpHttpRequest("POST", url, emptyMap(), "x".toByteArray(), 2_000, 4_000, maximumBodyBytes = limit ?: McpBoundedInput.TEXT_BYTES.toLong()))
                .use { it.body.readBytes().size }
        }.getOrNull()
        check(fetch(McpClient.MAX_CALL_BYTES.toLong()) == 3 * MIB) { "the direct adapter reads a 3 MiB body when the request allows it" }
        check(fetch(null) == null) { "the direct adapter keeps 1 MiB unless the request allows more" }
    } finally {
        bodyServer.stop(0)
    }

    println("MCP image reply checks passed: a 3 MiB picture is delivered, the maximum result fits the derived cap, an oversized reply is refused, text keeps 1 MiB, listings keep 1 MiB, the direct adapter honours the request limit")
}
