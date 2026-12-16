package nodellm.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.InputStream

/** Review fixes of 17 October: bounded tools/list paging, SSE reply without waiting for EOF, skill registry size, MCP token updates. */
fun main() {
    // Paging: a repeated cursor stops, endless distinct cursors fail at the page limit, tools are capped at 256.
    var calls = 0
    check(McpToolPages.list { calls++; JsonParser.parseString("""{"tools":[],"nextCursor":"same"}""").asJsonObject }.isEmpty() && calls == 2) { "repeated cursor: $calls pages" }
    calls = 0; check(runCatching { McpToolPages.list { calls++; JsonParser.parseString("""{"tools":[],"nextCursor":"c$calls"}""").asJsonObject } }.isFailure && calls == 32)
    val many = (1..300).joinToString(",") { """{"name":"t$it"}""" }
    check(McpToolPages.list { JsonParser.parseString("""{"tools":[$many]}""").asJsonObject }.size == 256)

    // SSE: the reply is returned as soon as it arrives, past notifications and other ids; the stream may stay open.
    val events = "event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\n" +
        "data: {\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{}}\n\n: keep-alive\n\ndata: [{\"jsonrpc\":\"2.0\",\n" +
        "data: \"id\":4,\"result\":{\"ok\":true}}]\n\n"
    val open = object : InputStream() {
        val bytes = events.toByteArray(); var at = 0
        override fun read(): Int = if (at < bytes.size) bytes[at++].toInt() and 255 else error("stream still open: the reader waited for EOF")
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (at >= bytes.size) error("stream still open: the reader waited for EOF")
            val n = minOf(length, bytes.size - at); System.arraycopy(bytes, at, buffer, offset, n); at += n; return n
        }
    }
    check(McpClient.reply(open, 4)?.getAsJsonObject("result")?.get("ok")?.asBoolean == true) { "multi-line batch reply found without EOF" }
    check(McpClient.reply("data: {\"id\":1,\"result\":{}}\n\n".byteInputStream(), 2) == null && McpClient.reply(JsonParser.parseString("""{"id":5,"result":{}}"""), 5) != null)
    val endless = object : InputStream() { var given = 0L; override fun read(): Int { check(++given <= 2L * McpClient.MAX_BYTES) { "read past the budget" }; return 'x'.code } }
    check(runCatching { McpClient.reply(endless, 1) }.exceptionOrNull()?.message == "MCP reply exceeds 1 MiB" && endless.given <= McpClient.MAX_BYTES + 8192L) { "an endless line stops at the byte budget" }

    val dir = java.nio.file.Files.createTempDirectory("mcp-protocol").toFile()
    try {
        // Skills: escaped control characters can multiply the JSON size; the save is refused before the commit.
        val skills = ModelSkills(dir.resolve("skills")); var saved = 0
        val body = "\u0001".repeat(16_000)
        val refused = (1..24).firstOrNull { index -> runCatching { skills.save(ModelSkills.Entry("skill-$index", "Escaped body", body, 0, "test"), emptySet()) }.also { if (it.isSuccess) saved++ }.isFailure }
        check(refused != null && skills.list().size == saved && saved > 0) { "the registry stays readable with $saved skills" }
        check(dir.resolve("skills/model-skills.json").length() <= ModelSkills.MAX_BYTES)

        // MCP update: a failed registry commit keeps the old token; a failed token save restores the old registry.
        val secrets = mutableMapOf<String, String>(); var failVault = false
        val vault = object : SecretVault {
            override fun read(slot: String) = secrets[slot]
            override fun save(slot: String, secret: String) { check(!failVault) { "Keystore unavailable" }; if (secret.isBlank()) secrets.remove(slot) else secrets[slot] = secret }
        }
        val servers = McpServers(dir.resolve("mcp"), vault); val server = servers.add("srv", "https://mcp.example/mcp", "old-token-1"); servers.update(server.id, true, null, null)
        dir.resolve("mcp/servers.partial/x").mkdirs()
        check(runCatching { servers.update(server.id, null, null, "") }.isFailure && secrets["mcp-${server.id}"] == "old-token-1" && servers.list().single().hasToken)
        dir.resolve("mcp/servers.partial").deleteRecursively(); failVault = true
        check(runCatching { servers.update(server.id, false, null, "new-token-1") }.isFailure && servers.list().single().enabled && secrets["mcp-${server.id}"] == "old-token-1")
        failVault = false; check(!servers.update(server.id, null, null, "").hasToken && secrets.isEmpty())
    } finally { dir.deleteRecursively() }
    println("MCP protocol checks passed: bounded paging, SSE reply before EOF, bounded skill registry, transactional token updates")
}
