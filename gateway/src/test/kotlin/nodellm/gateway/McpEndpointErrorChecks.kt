package nodellm.gateway

/**
 * Regression: a malformed MCP URL made URI() throw an exception whose text echoed the whole input, including a query secret, into the
 * 502 reply. It is a 400 with a fixed message, and the reply never contains the input.
 */
fun main() {
    val secretUrl = "https://h.example/p?t=SECRETVALUE x"
    val servers = McpServers(null, McpMemoryVault())
    val reply = McpAdminRoutes(servers).handle("POST", "/api/admin/mcp", """{"name":"h","url":"$secretUrl"}""".toByteArray())
        ?: error("the MCP admin route answers")
    check(reply.status == 400) { "a malformed endpoint is a 400, got ${reply.status}" }
    check(!reply.body.contains("SECRETVALUE")) { "the reply never echoes the endpoint: ${reply.body}" }
    val refusal = runCatching { McpEndpoint.validated(secretUrl) }.exceptionOrNull()
    check(refusal is IllegalArgumentException && refusal.message?.contains("SECRETVALUE") == false) { "the endpoint check refuses without the input: $refusal" }
    println("MCP endpoint error checks passed: a malformed endpoint is refused with a fixed message and the input is never echoed")
}
