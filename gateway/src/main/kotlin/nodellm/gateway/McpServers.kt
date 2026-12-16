package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.BuiltinToolHint
import java.io.File
import java.util.UUID

/** Platform storage for MCP tokens (Android Keystore on the phone); tokens never reach JS, logs or replies. */
interface SecretVault { fun read(slot: String): String?; fun save(slot: String, secret: String) }

/**
 * Master-configured MCP servers: enabled state, reviewed tools, the transport the master accepted, a ten-minute tool
 * cache and a negative cache for unreachable servers. Every connection goes through [open].
 */
class McpServers(private val directory: File?, private val vault: SecretVault, private val clock: () -> Long = System::currentTimeMillis,
                 private val builtin: BuiltinTools = BuiltinTools.standard(clock),
                 private val client: (String, String?) -> McpConnection = { url, token -> McpClient(url, token) }) {
    /** New servers start disabled: their tools reach the model only after the master enables the server and ticks them. */
    data class Server(val id: String, val name: String, val url: String, val enabled: Boolean = false,
                      val disabledTools: Set<String> = emptySet(), val hasToken: Boolean = false, val allowUnencrypted: Boolean = false)
    /** [state] is "disabled", "refused", "unreachable" or "enabled"; [retryInSeconds] is set while a server is held back. */
    data class Status(val state: String, val retryInSeconds: Long? = null)
    /** One whole discovery pass waits at most this long; servers that miss it are reported unreachable. */
    internal var discoveryDeadlineMillis = 10_000L
    private val registry = McpRegistryFile(directory)
    private val builtinSettings = BuiltinSettingsFile(directory)
    private val builtinSwitches = BuiltinServiceSwitches(builtinSettings, builtin.permissions)
    private val cache = mutableMapOf<String, Pair<Long, List<McpClient.Tool>>>()
    /** Resources and prompts of one server, discovered over one session and cached like the tools. */
    internal class Extras(val at: Long, val resources: List<McpClient.Resource>, val prompts: List<McpClient.Prompt>)
    private val extras = mutableMapOf<String, Extras>()
    private val backoff = McpBackoff(clock)
    private var cacheGeneration = 0L

    /** The master's servers, as persisted. The built-in server is not among them: see [all]. */
    @Synchronized fun list(): List<Server> = registry.read()

    /** The built-in server first, then the master's servers: what discovery, the admin page and the name checks use. */
    @Synchronized fun all(): List<Server> = listOf(builtinServer()) + list()

    @Synchronized fun add(name: String, url: String, token: String?, allowUnencrypted: Boolean = false): Server {
        require(name.matches(Regex("[A-Za-z0-9][A-Za-z0-9 _-]{0,39}"))) { "Name: 1–40 letters, digits, spaces, - or _" }
        val endpoint = McpEndpoint.validated(url); val servers = list(); require(servers.size < 8) { "At most 8 MCP servers" }
        require(all().none { it.name.equals(name, true) }) { "A server with this name exists" }
        val secret = token?.let(McpToken::parse)
        // Refused now rather than at the first call: a token or plain http must never be saved for an endpoint that cannot take it.
        McpEndpoint.requireTransport(endpoint, allowUnencrypted, hasToken = secret != null)
        val server = Server(UUID.randomUUID().toString(), name, url.trim(), enabled = false, hasToken = secret != null, allowUnencrypted = allowUnencrypted)
        // Registry first, like update: a failed token save rolls the registry back instead of orphaning the secret.
        registry.write(servers + server)
        if (secret != null) try { vault.save("mcp-${server.id}", secret) } catch (error: Exception) { registry.write(servers); throw error }
        return server
    }
    @Synchronized fun update(id: String, enabled: Boolean?, disabledTools: Set<String>?, token: String?, allowUnencrypted: Boolean? = null): Server {
        if (id == BuiltinTools.SERVER_ID) return updateBuiltin(enabled, disabledTools, token, allowUnencrypted)
        val current = list().find { it.id == id } ?: throw NoSuchElementException("MCP server unavailable")
        // null leaves the token alone; blank clears it (hasToken=false); anything else must pass validation before any write.
        val secret = token?.let(McpToken::parse)
        val next = current.copy(enabled = enabled ?: current.enabled, disabledTools = disabledTools ?: current.disabledTools,
            hasToken = if (token == null) current.hasToken else secret != null, allowUnencrypted = allowUnencrypted ?: current.allowUnencrypted)
        // A new token must suit the endpoint. Acknowledgement changes are never refused here: connecting is what is refused, so withdrawing is always possible.
        if (secret != null) McpEndpoint.requireTransport(McpEndpoint.validated(next.url), next.allowUnencrypted, hasToken = true)
        // Registry first: a failed commit leaves the old token; a failed token save restores the old registry.
        val previous = list(); registry.write(previous.map { if (it.id == id) next else it })
        try { if (token != null) vault.save("mcp-$id", secret ?: "") } catch (error: Exception) { registry.write(previous); throw error }
        if (token != null || next.enabled != current.enabled) backoff.clear(id)
        cache.remove(id); extras.remove(id); cacheGeneration++; return next
    }
    @Synchronized fun remove(id: String): Boolean {
        require(id != BuiltinTools.SERVER_ID) { "The built-in tools cannot be removed; disable them instead" }
        val servers = list(); if (servers.none { it.id == id }) return false
        registry.write(servers.filter { it.id != id }); cache.remove(id); extras.remove(id); backoff.clear(id); cacheGeneration++
        vault.save("mcp-$id", ""); return true // registry first: a failed commit keeps the token
    }

    /** Tools of one server, from cache for ten minutes. [refresh] is the master's retry: it clears the negative cache and reconnects. */
    fun tools(id: String, refresh: Boolean = false): List<McpClient.Tool> {
        val (server, generation) = synchronized(this) { (all().find { it.id == id } ?: throw NoSuchElementException("MCP server unavailable")) to cacheGeneration }
        synchronized(this) {
            if (refresh) backoff.clear(id)
            else {
                cache[id]?.takeIf { clock() - it.first < TOOL_TTL_MILLIS }?.let { return it.second }
                unavailable(server)?.let { throw it }
            }
        }
        val connection = open(server)
        val tools = try { connection.use { it.tools() } } catch (error: Exception) { recordFailure(id, generation, error); throw error }
        // An update/remove during the fetch bumps the generation: its stale result must not resurrect the entry.
        synchronized(this) { if (generation == cacheGeneration) { cache[id] = clock() to tools; backoff.clear(id) } }
        return tools
    }

    /** The master's view of one server: whether it is off, refused, held back by the negative cache, or enabled. */
    @Synchronized fun status(server: Server): Status {
        if (!server.enabled) return Status("disabled")
        val entry = backoff.entry(server.id)?.takeIf { backoff.remainingMillis(server.id) > 0 } ?: return Status("enabled")
        return Status(if (entry.refused) "refused" else "unreachable", secondsLeft(server.id))
    }

    fun discover(): McpDiscovery = McpDiscoverer(this).run()
    /** Enabled tools of enabled servers, as "server/tool" with their metadata, for the model's search. */
    fun usable(): List<Pair<Server, McpClient.Tool>> = discover().tools
    fun usableResources(): List<Pair<Server, McpClient.Resource>> = discover().resources
    fun usablePrompts(): List<Pair<Server, McpClient.Prompt>> = discover().prompts

    /** Cached for the same ten minutes as the tools; neither listing is a failure that starts the negative cache. */
    internal fun extrasOf(server: Server): Extras {
        val generation = synchronized(this) {
            extras[server.id]?.takeIf { clock() - it.at < TOOL_TTL_MILLIS }?.let { return it }
            if (backoff.remainingMillis(server.id) > 0) return Extras(0L, emptyList(), emptyList())
            cacheGeneration
        }
        // An unreachable server or an unreadable token yields nothing for this listing; only a server that answered is cached.
        val attempt = runCatching { open(server).use { connection ->
            val resources = runCatching { connection.resources() }; val prompts = runCatching { connection.prompts() }
            Triple(resources.getOrDefault(emptyList()), prompts.getOrDefault(emptyList()), resources.isSuccess || prompts.isSuccess)
        } }.getOrNull()
        if (attempt == null || !attempt.third) return Extras(0L, emptyList(), emptyList())
        // An update/remove during the fetch bumps the generation: its stale listing must not be cached.
        return Extras(clock(), attempt.first, attempt.second).also { fetched -> synchronized(this) { if (generation == cacheGeneration) extras[server.id] = fetched } }
    }

    /** The built-in server has no token or transport: only enabled and disabledTools can change. Its tools are never removed. */
    private fun updateBuiltin(enabled: Boolean?, disabledTools: Set<String>?, token: String?, allowUnencrypted: Boolean?): Server {
        require(token == null && allowUnencrypted == null) { "The built-in tools take no token or connection settings" }
        val current = builtinSettings.read()
        builtinSettings.write(current.copy(enabled = enabled ?: current.enabled, disabledTools = disabledTools ?: current.disabledTools))
        invalidateBuiltin()
        return builtinServer()
    }
    private fun invalidateBuiltin() { cache.remove(BuiltinTools.SERVER_ID); extras.remove(BuiltinTools.SERVER_ID); cacheGeneration++ }

    /** The built-in tools the master has switched on, with their argument names, for the prompt; empty while the server is off. */
    @Synchronized fun builtinHints(): List<BuiltinToolHint> = builtinSettings.read().takeIf { it.enabled }?.let { settings ->
        BuiltinConnection(builtin, builtinSwitches.switchedOn()).tools().filter { it.name !in settings.disabledTools }
            .map { BuiltinToolHint(it.name, it.schema?.getAsJsonObject("properties")?.keySet()?.toList().orEmpty()) }
    }.orEmpty()

    /** Names of the enabled external servers in master order: the system line names them so the model searches them with mcp.tools. */
    @Synchronized fun enabledExternalNames(): List<String> = list().filter { it.enabled }.map { it.name }

    /** The Android service switches of the built-in server, for the admin page. */
    @Synchronized fun builtinServices(): List<ServiceState> = builtinSwitches.states()

    /** Turns one service switch on or off. ON without the Android permission changes nothing and returns PERMISSION_NEEDED. */
    @Synchronized fun setBuiltinService(service: BuiltinService, on: Boolean): SwitchChange =
        builtinSwitches.set(service, on).also { if (it == SwitchChange.CHANGED) invalidateBuiltin() }

    /** Called after Android answers the permission request: the switch is ON only if the permission was granted. */
    @Synchronized fun completeBuiltinServiceRequest(service: BuiltinService) { builtinSwitches.completeRequest(service); invalidateBuiltin() }
    private fun builtinServer(): Server = builtinSettings.read().let { Server(BuiltinTools.SERVER_ID, BuiltinTools.SERVER_NAME, "", it.enabled, it.disabledTools) }

    /** One tool call, or one resource/prompt read through the reserved names; only what the server listed is reachable. */
    fun call(serverName: String, tool: String, arguments: JsonObject): Pair<String, Boolean> {
        val generation = synchronized(this) { cacheGeneration }
        val server = enabledNamed(serverName)
        val read = McpReads.parse(tool, arguments)
        if (read == null) require(tool !in server.disabledTools && offered(server, tool)) { "Tool $tool is not available on $serverName" }
        else require(advertised(server, read)) { "The requested resource or prompt is not listed by $serverName" }
        // A disable/remove during the discovery fetch must win over this in-flight call.
        val current = synchronized(this) { cacheGeneration }
        val now = enabledNamed(serverName)
        require(current == generation && (read != null || tool !in now.disabledTools)) { "MCP server changed: $serverName" }
        return open(now).use { connection -> if (read == null) connection.call(tool, arguments) else Pair(McpReads.run(connection, read), false) }
    }

    /** The only way to reach a server: the transport its record allows, then the client. A refusal is not an unreachable server. */
    private fun open(server: Server): McpConnection {
        if (server.id == BuiltinTools.SERVER_ID) return BuiltinConnection(builtin, builtinSwitches.switchedOn())
        McpEndpoint.requireTransport(McpEndpoint.validated(server.url), server.allowUnencrypted, server.hasToken)
        return client(server.url, if (server.hasToken) vault.read("mcp-${server.id}") else null)
    }
    /** The built-in tools are checked against the registry, so a service that is switched off answers with its off text rather than "not available". */
    private fun offered(server: Server, tool: String): Boolean =
        if (server.id == BuiltinTools.SERVER_ID) builtin.find(tool) != null else tools(server.id).any { it.name == tool }
    private fun advertised(server: Server, read: McpRead): Boolean {
        val found = extrasOf(server)
        return when (read) {
            is McpRead.Resource -> found.resources.any { it.uri == read.uri }
            is McpRead.Prompt -> found.prompts.any { it.name == read.name }
        }
    }
    private fun enabledNamed(serverName: String): Server {
        val server = all().find { it.name == serverName || (it.id == BuiltinTools.SERVER_ID && BuiltinTools.answersTo(serverName)) }
            ?: throw IllegalArgumentException("MCP server unavailable: $serverName")
        require(server.enabled) { "MCP server disabled: ${server.name}" }
        return server
    }

    @Synchronized internal fun holdUnreachable(id: String) { backoff.hold(id) }
    @Synchronized private fun unavailable(server: Server): McpUnavailable? = if (backoff.remainingMillis(server.id) > 0) McpUnavailable(server.name, secondsLeft(server.id), backoff.refused(server.id)) else null
    @Synchronized internal fun unavailableNotice(id: String, name: String): String = McpUnavailable(name, secondsLeft(id), backoff.refused(id)).message.orEmpty()
    private fun secondsLeft(id: String): Long = (backoff.remainingMillis(id) + 999) / 1000
    private fun recordFailure(id: String, generation: Long, error: Exception) {
        synchronized(this) { if (generation == cacheGeneration) backoff.failed(id, refused = error.message.orEmpty().startsWith("The MCP server refused")) }
    }
    private companion object { const val TOOL_TTL_MILLIS = 600_000L }
}
