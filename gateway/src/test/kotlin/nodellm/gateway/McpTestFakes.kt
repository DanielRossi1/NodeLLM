package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.Identity
import nodellm.core.Role
import nodellm.core.Scopes

/** Turns the built-in server off, so a check that counts external servers' tools sees only those. */
internal fun McpServers.withoutBuiltin(): McpServers = also { update(BuiltinTools.SERVER_ID, false, null, null) }

/** In-memory vault shared by the MCP regression checks. */
internal class McpMemoryVault : SecretVault {
    val secrets = mutableMapOf<String, String>()
    override fun read(slot: String) = secrets[slot]
    override fun save(slot: String, secret: String) { if (secret.isBlank()) secrets.remove(slot) else secrets[slot] = secret }
}

/**
 * A scripted MCP server. [dials] counts connections opened. While [failing] is set, listing fails with [failure];
 * a [hold] latch blocks listing until released, for deadline checks. Calls answer "<label>:<tool>".
 */
internal class McpScriptedServer(private val label: String, private val toolNames: List<String> = listOf("get_weather"),
                                 private val resources: List<McpClient.Resource> = emptyList(), private val prompts: List<McpClient.Prompt> = emptyList()) {
    var dials = 0
    var failing = false
    var failure: Exception = IllegalStateException("connection refused")
    var hold: java.util.concurrent.CountDownLatch? = null
    val calls = mutableListOf<Pair<String, JsonObject>>()

    fun connection(): McpConnection { dials++; return object : McpConnection {
        override fun tools(): List<McpClient.Tool> {
            hold?.await(5, java.util.concurrent.TimeUnit.SECONDS)
            if (failing) throw failure
            return toolNames.map { McpClient.Tool(it, "Tool $it", null) }
        }
        override fun call(name: String, arguments: JsonObject): Pair<String, Boolean> { calls += name to arguments; return "$label:$name" to false }
        override fun resources(): List<McpClient.Resource> = resources
        override fun prompts(): List<McpClient.Prompt> = prompts
        override fun readResource(uri: String): String = "$label read:$uri"
        override fun getPrompt(name: String, arguments: Map<String, String>): String = "$label prompt:$name $arguments"
    } }
}

internal val mcpIdentity = Identity("master", "native", Role.MASTER, Scopes.user)
