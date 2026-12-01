package nodellm.gateway

import nodellm.core.*

/** MCP discovery defaults to ASK, is managed by the master, and is never reachable by a non-master identity. */
fun main() {
    check(McpFindTool.DEFAULT_DECISION == Decision.ASK) { "mcp.tools must default to ASK" }
    check(McpFindTool.NAME in AdminRoutes.managedTools) { "mcp.tools must be a managed policy" }
    val masterOnly = setOf(McpFindTool.NAME, McpCallTool.NAME)
    val toolScopes = masterOnly.map { "tool:$it" }.toSet()
    val master = Identity("master", "native", Role.MASTER, Scopes.user + toolScopes)
    val client = Identity("user-1", "client-1", Role.USER, Scopes.user + toolScopes)
    // Even an explicit ALLOW rule cannot open MCP to a client: the shared credentials belong to the master.
    val allowing = ToolPolicy(masterOnly.associateWith { Decision.ALLOW }, masterOnly)
    fun request(identity: Identity, tool: String) = ToolRequest(identity, "conversation-1", tool, "digest", identity.userId)
    for (tool in masterOnly) {
        check(allowing.decide(request(client, tool), now = 0) == Decision.DENY) { "client must be denied $tool" }
        check(allowing.decide(request(master, tool), now = 0) == Decision.ALLOW) { "master keeps $tool" }
    }
    // The default policy also keeps a client out; a master listing still asks first.
    val defaults = ToolPolicy(mapOf(McpFindTool.NAME to McpFindTool.DEFAULT_DECISION), setOf(McpFindTool.NAME))
    check(defaults.decide(request(client, McpFindTool.NAME), now = 0) == Decision.DENY) { "client denied mcp.tools by default" }
    check(defaults.decide(request(master, McpFindTool.NAME), now = 0) == Decision.ASK) { "master asked before mcp.tools" }
    println("MCP discovery policy checks passed: mcp.tools defaults to ASK and is managed; non-master identities are denied MCP discovery and calls, whatever the rule says")
}
