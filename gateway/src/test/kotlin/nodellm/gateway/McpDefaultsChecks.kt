package nodellm.gateway

import nodellm.core.*

/** P0 item 1: new MCP servers start disabled; a stored servers.json record keeps its enabled flag when read. */
fun main() {
    val vault = McpMemoryVault()
    val weather = McpScriptedServer("weather")
    val dir = java.nio.file.Files.createTempDirectory("mcp-defaults").toFile()
    try {
        val registry = McpServers(dir, vault) { _, _, _ -> weather.connection() }.withoutBuiltin()
        val added = registry.add("weather", "https://mcp.example/mcp", null)
        check(!added.enabled && registry.list().single().enabled.not()) { "a new server is added disabled" }
        check(registry.usable().isEmpty() && weather.dials == 0) { "a disabled server is not dialled for discovery" }
        check("No MCP server is connected" in McpFindTool(registry).execute(mcpIdentity, mapOf("query" to "*")) { false }.output)
        check(!McpCallTool(registry).definition.ready) { "mcp.call is not offered until a server is enabled" }

        // Review then enable: the discovered tools appear only after the master enables the server.
        registry.update(added.id, true, null, null)
        check(registry.usable().map { it.second.name } == listOf("get_weather") && "server weather, tool get_weather" in McpFindTool(registry).execute(mcpIdentity, mapOf("query" to "weather")) { false }.output)

        // A servers.json written before this change: explicit flags are kept, reading never rewrites the file.
        val legacyDir = java.nio.file.Files.createTempDirectory("mcp-legacy").toFile()
        try {
            val file = java.io.File(legacyDir, "servers.json")
            file.writeText("""[{"id":"a1","name":"old-on","url":"https://old.example/mcp","enabled":true,"disabledTools":["x"],"hasToken":false},""" +
                """{"id":"b2","name":"old-off","url":"https://old2.example/mcp","enabled":false,"disabledTools":[],"hasToken":false},""" +
                """{"id":"c3","name":"old-bare","url":"https://old3.example/mcp","disabledTools":[],"hasToken":false}]""")
            val before = file.readBytes()
            val legacy = McpServers(legacyDir, vault) { _, _, _ -> weather.connection() }.withoutBuiltin()
            val listed = legacy.list()
            check(listed.map { it.name to it.enabled } == listOf("old-on" to true, "old-off" to false, "old-bare" to false)) { "stored flags are kept: $listed" }
            check(listed[0].disabledTools == setOf("x") && !listed[0].allowUnencrypted) { "legacy fields read as before, the new flag defaults to off" }
            check(file.readBytes().contentEquals(before)) { "reading the registry never rewrites a stored record" }
            check(legacy.usable().map { it.first.name } == listOf("old-on")) { "only the stored enabled server is used" }
            // A record without disabledTools reads as none disabled; once enabled its tools are usable (no null dereference).
            val bare = listed.single { it.name == "old-bare" }
            check(bare.disabledTools.isEmpty()) { "a legacy record without disabledTools reads as none disabled" }
            legacy.update(bare.id, true, null, null)
            check("old-bare" in legacy.usable().map { it.first.name }) { "an enabled legacy record without disabledTools is usable" }
            legacy.update(listed.single { it.name == "old-off" }.id, true, null, null)
            check(legacy.list().single { it.name == "old-off" }.enabled) { "the master's enable is persisted" }
        } finally { legacyDir.deleteRecursively() }
    } finally { dir.deleteRecursively() }
    println("MCP defaults checks passed: new servers start disabled, legacy enabled flags are kept and not rewritten")
}
