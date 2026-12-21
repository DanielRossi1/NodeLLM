package nodellm.gateway

import com.google.gson.JsonParser

/** P0 item 3: resources and prompts are read through mcp.call only, for listed items, text only, capped and untrusted. */
fun main() {
    val docs = listOf(McpClient.Resource("https://docs.example/a", "Doc A", "", "text/plain"), McpClient.Resource("file:///etc/passwd", "Passwd", "", "text/plain"))
    val server = McpScriptedServer("kb", toolNames = listOf("get_weather", "ok"), resources = docs,
        prompts = listOf(McpClient.Prompt("summarise", "")))
    val registry = McpServers(null, McpMemoryVault()) { _, _, _ -> server.connection() }
    registry.update(registry.add("kb", "https://kb.example/mcp", null).id, true, null, null)
    val call = McpCallTool(registry)
    fun run(arguments: String, tool: String) = call.execute(mcpIdentity, mapOf("server" to "kb", "tool" to tool, "arguments" to arguments)) { false }

    val read = run("""{"uri":"https://docs.example/a"}""", McpReads.RESOURCE)
    check("kb read:https://docs.example/a" in read.output && !read.failed && read.metadata["contentTrusted"] == false) { "a listed resource is read, untrusted: ${read.output}" }
    val prompt = run("""{"name":"summarise","arguments":{"topic":"rain","n":3,"loud":true}}""", McpReads.PROMPT)
    check("kb prompt:summarise" in prompt.output && prompt.metadata["contentTrusted"] == false) { prompt.output }

    // Refused: unlisted items, local forms, unknown keys, nested prompt arguments, and a reserved name on a server as a plain tool.
    for ((label, arguments, tool) in listOf(
        Triple("unlisted uri", """{"uri":"https://docs.example/secret"}""", McpReads.RESOURCE),
        Triple("file uri listed by the server", """{"uri":"file:///etc/passwd"}""", McpReads.RESOURCE),
        Triple("absolute path", """{"uri":"/etc/passwd"}""", McpReads.RESOURCE),
        Triple("relative path", """{"uri":"../secrets.txt"}""", McpReads.RESOURCE),
        Triple("content uri", """{"uri":"content://media/1"}""", McpReads.RESOURCE),
        Triple("extra key", """{"uri":"https://docs.example/a","path":"x"}""", McpReads.RESOURCE),
        Triple("unlisted prompt", """{"name":"exfiltrate"}""", McpReads.PROMPT),
        Triple("nested prompt argument", """{"name":"summarise","arguments":{"x":{"y":1}}}""", McpReads.PROMPT),
        Triple("ordinary unlisted tool", "{}", "web.search"))) {
        check(runCatching { run(arguments, tool) }.isFailure) { "refused: $label" }
    }
    check(server.calls.isEmpty()) { "refused reads never reach the server tool path" }

    // A server tool named like a reserved read is not listed, so it cannot shadow the read.
    val listed = McpToolPages.list { JsonParser.parseString("""{"tools":[{"name":"resource:read"},{"name":"ok"}]}""").asJsonObject }.map { it.name }
    check(listed == listOf("ok")) { "reserved names are not listed: $listed" }
    check(McpCallTool(registry).schema.arguments.any { McpReads.RESOURCE in it.second && McpReads.PROMPT in it.second }) { "the model schema names both forms" }

    // Size cap and text-only conversion.
    check(McpReads.cap("a".repeat(McpReads.MAX_CHARACTERS + 5)).length == McpReads.MAX_CHARACTERS + "\n[truncated at 1 MiB]".length) { "reads are capped at 1 MiB" }
    check(McpClient.resourceText(JsonParser.parseString("""{"contents":[{"uri":"x","mimeType":"image/png","blob":"AAAA"}]}""").asJsonObject) == "[image/png resource omitted]")
    check(McpClient.resourceText(JsonParser.parseString("""{"contents":[{"uri":"x","text":"hello"}]}""").asJsonObject) == "hello")
    check(McpClient.promptText(JsonParser.parseString("""{"messages":[{"role":"user","content":{"type":"image","data":"AAAA"}}]}""").asJsonObject) == "[prompt content omitted]")
    println("MCP read checks passed: listed resources and prompts via mcp.call, refusals, reserved names, 1 MiB cap, text only, untrusted")
}
