package nodellm.gateway

import nodellm.core.AtomicWrite
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.util.UUID

/** Platform storage for MCP tokens (Android Keystore on the phone); tokens never reach JS, logs or replies. */
interface SecretVault { fun read(slot: String): String?; fun save(slot: String, secret: String) }

/** Master-configured MCP servers, their enabled state, disabled tools and a short-lived tool cache. */
class McpServers(private val directory: File?, private val vault: SecretVault, private val clock: () -> Long = System::currentTimeMillis,
                 private val client: (String, String?) -> McpConnection = { url, token -> McpClient(url, token) }) {
    data class Server(val id: String, val name: String, val url: String, val enabled: Boolean = true,
                      val disabledTools: Set<String> = emptySet(), val hasToken: Boolean = false)
    private val gson = Gson(); private var memory = emptyList<Server>()
    private val cache = mutableMapOf<String, Pair<Long, List<McpClient.Tool>>>()
    private var cacheGeneration = 0L
    private val file get() = directory?.let { File(it, "servers.json") }

    @Synchronized fun list(): List<Server> = file?.takeIf { it.exists() }?.let {
        gson.fromJson<List<Server>>(it.readText(), object : TypeToken<List<Server>>() {}.type).map { s -> s.copy(disabledTools = s.disabledTools ?: emptySet()) }
    } ?: if (file == null) memory else emptyList()

    @Synchronized fun add(name: String, url: String, token: String?): Server {
        require(name.matches(Regex("[A-Za-z0-9][A-Za-z0-9 _-]{0,39}"))) { "Name: 1–40 letters, digits, spaces, - or _" }
        McpEndpoint.validated(url); val servers = list(); require(servers.size < 8) { "At most 8 MCP servers" }
        require(servers.none { it.name.equals(name, true) }) { "A server with this name exists" }
        val secret = token?.let(McpToken::parse)
        val server = Server(UUID.randomUUID().toString(), name, url.trim(), hasToken = secret != null)
        // Registry first, like update: a failed token save rolls the registry back instead of orphaning the secret.
        write(servers + server)
        if (secret != null) try { vault.save("mcp-${server.id}", secret) } catch (error: Exception) { write(servers); throw error }
        return server
    }
    @Synchronized fun update(id: String, enabled: Boolean?, disabledTools: Set<String>?, token: String?): Server {
        val current = list().find { it.id == id } ?: throw NoSuchElementException("MCP server unavailable")
        // null leaves the token alone; blank clears it (hasToken=false); anything else must pass validation before any write.
        val secret = token?.let(McpToken::parse)
        val next = current.copy(enabled = enabled ?: current.enabled, disabledTools = disabledTools ?: current.disabledTools,
            hasToken = if (token == null) current.hasToken else secret != null)
        // Registry first: a failed commit leaves the old token; a failed token save restores the old registry.
        val previous = list(); write(previous.map { if (it.id == id) next else it })
        try { if (token != null) vault.save("mcp-$id", secret ?: "") } catch (error: Exception) { write(previous); throw error }
        cache.remove(id); cacheGeneration++; return next
    }
    @Synchronized fun remove(id: String): Boolean {
        val servers = list(); if (servers.none { it.id == id }) return false
        write(servers.filter { it.id != id }); cache.remove(id); cacheGeneration++; vault.save("mcp-$id", ""); return true // registry first: a failed commit keeps the token
    }

    /** Tools of one server, from cache for ten minutes; [refresh] reconnects. Disabled tools stay listed for the master. */
    fun tools(id: String, refresh: Boolean = false): List<McpClient.Tool> {
        val snapshot = synchronized(this) { (list().find { it.id == id } ?: throw NoSuchElementException("MCP server unavailable")) to cacheGeneration }
        val server = snapshot.first
        synchronized(this) { cache[id]?.takeIf { !refresh && clock() - it.first < 600_000 }?.let { return it.second } }
        val tools = client(server.url, if (server.hasToken) vault.read("mcp-$id") else null).use { it.tools() }
        // An update/remove during the fetch bumps the generation: its stale result must not resurrect the entry.
        synchronized(this) { if (snapshot.second == cacheGeneration) cache[id] = clock() to tools }; return tools
    }
    /** Enabled tools of enabled servers, as "server/tool" with their metadata, for the model's search. */
    fun usable(): List<Pair<Server, McpClient.Tool>> = list().filter { it.enabled }.flatMap { server ->
        runCatching { tools(server.id) }.getOrDefault(emptyList()).filter { it.name !in server.disabledTools }.map { server to it }
    }
    fun usableResources(): List<Pair<Server, McpClient.Resource>> = list().filter { it.enabled }.flatMap { server ->
        runCatching { client(server.url, if (server.hasToken) vault.read("mcp-${server.id}") else null).use { it.resources() } }.getOrDefault(emptyList()).map { server to it }
    }
    fun usablePrompts(): List<Pair<Server, McpClient.Prompt>> = list().filter { it.enabled }.flatMap { server ->
        runCatching { client(server.url, if (server.hasToken) vault.read("mcp-${server.id}") else null).use { it.prompts() } }.getOrDefault(emptyList()).map { server to it }
    }
    fun call(serverName: String, tool: String, arguments: com.google.gson.JsonObject): Pair<String, Boolean> {
        val generation = synchronized(this) { cacheGeneration }
        val server = list().find { it.name == serverName && it.enabled } ?: throw IllegalArgumentException("MCP server unavailable: $serverName")
        require(tool !in server.disabledTools && tools(server.id).any { it.name == tool }) { "Tool $tool is not available on $serverName" }
        // A disable/remove during the discovery fetch must win over this in-flight call.
        val current = synchronized(this) { cacheGeneration }
        val now = list().find { it.name == serverName && it.enabled } ?: throw IllegalArgumentException("MCP server unavailable: $serverName")
        require(current == generation && tool !in now.disabledTools) { "MCP server changed: $serverName" }
        return client(now.url, if (now.hasToken) vault.read("mcp-${now.id}") else null).use { it.call(tool, arguments) }
    }
    private fun write(servers: List<Server>) {
        val target = file ?: run { memory = servers; return }
        check(target.parentFile.isDirectory || target.parentFile.mkdirs())
        AtomicWrite.write(target, gson.toJson(servers).toByteArray(), "Could not save MCP servers", File(target.parentFile, "servers.partial"))
    }
}
