package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.Identity
import nodellm.core.Role
import nodellm.core.Scopes
import java.io.File
import java.nio.file.Files

/** A damaged servers.json or builtin.json never breaks chat or capabilities: hints and tools tolerate it, the admin page reports it, the file is kept. */
fun main() {
    val vault = McpMemoryVault()
    val noConnection: (String, String?, TlsTrust) -> McpConnection = { _, _, _ -> error("no connection in this check") }
    val bad = mapOf(
        "empty" to "",
        "not json" to "{{{ nope",
        "not a list" to """{"servers":[]}""",
        "invalid trust" to """[{"id":"22222222-2222-2222-2222-222222222222","name":"bad","url":"https://mcp.example/mcp","enabled":true,"tlsTrust":{"mode":"pinned"}}]""")
    val user = Identity("u", "c", Role.USER, Scopes.user)
    for ((label, text) in bad) {
        val dir = Files.createTempDirectory("mcp-corrupt").toFile()
        File(dir, "servers.json").writeText(text)
        val builtinText = if (text.isEmpty()) "" else "[1,2]"; File(dir, "builtin.json").writeText(builtinText)
        val servers = McpServers(dir, vault, { 0L }, client = noConnection)
        // The reads a chat submit and /api/capabilities make.
        check(runCatching { servers.enabledExternalNames() }.getOrNull() == emptyList<String>()) { "$label: external hints tolerate the file" }
        check(runCatching { servers.builtinHints() }.isSuccess) { "$label: builtin hints tolerate the file" }
        check(runCatching { McpFindTool(servers).definition; McpCallTool(servers).definition }.isSuccess) { "$label: tool definitions tolerate the file" }
        check(runCatching { McpFindTool(servers).execute(user, mapOf("query" to "*")) { false } }.isSuccess) { "$label: mcp.tools still answers" }
        val listing = JsonParser.parseString(McpAdminRoutes(servers).handle("GET", "/api/admin/mcp", ByteArray(0))!!.body).asJsonObject
        val problems = listing.getAsJsonArray("fileProblems").map { it.asString }
        check(problems.size == 2 && problems.any { "servers.json" in it } && problems.any { "builtin.json" in it }) { "$label: the admin listing shows both file errors: $problems" }
        check(problems.none { text.length > 3 && text in it }) { "$label: no file content in the error" }
        check(listing.getAsJsonArray("servers").any { it.asJsonObject.get("id").asString == BuiltinTools.SERVER_ID }) { "$label: the built-in server is still listed" }
        check(File(dir, "servers.json").readText() == text) { "$label: reading never rewrites the file" }

        // A write keeps a copy of the damaged file first, then the problem is gone.
        val added = servers.add("fresh", "https://mcp.example/mcp", null)
        check(File(dir, "servers.json.corrupt").readText() == text) { "$label: the damaged servers.json is kept as .corrupt before the rewrite" }
        servers.update(BuiltinTools.SERVER_ID, false, null, null)
        check(File(dir, "builtin.json.corrupt").readText() == builtinText) { "$label: the damaged builtin.json is kept as .corrupt before the rewrite" }
        check(servers.fileProblems().isEmpty() && servers.list().single().id == added.id) { "$label: after the rewrite the files read fine" }
        // A second damage keeps the first copy and does not overwrite it.
        File(dir, "servers.json").writeText("again broken")
        servers.add("second", "https://mcp.example/two", null)
        check(File(dir, "servers.json.corrupt").readText() == text && File(dir, "servers.json.corrupt.1").readText() == "again broken") { "$label: an earlier .corrupt copy is never overwritten" }
    }
    // A healthy file reports nothing.
    val healthy = McpServers(Files.createTempDirectory("mcp-ok").toFile(), vault, { 0L }, client = noConnection)
    check(healthy.fileProblems().isEmpty()) { "healthy files report no problem" }
    println("MCP corrupt file checks passed: empty, malformed, non-list and invalid-trust files; hints, tools and mcp.tools; admin report; .corrupt copies")
}
