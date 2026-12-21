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
                 private val failures: NetworkFailureClassifier = NetworkFailureClassifier.NONE,
                 private val client: (String, String?, TlsTrust) -> McpConnection = { url, token, tls -> McpClient(url, token, tls = tls) }) {
    /** New servers start disabled: their tools reach the model only after the master enables the server and ticks them. */
    data class Server(val id: String, val name: String, val url: String, val enabled: Boolean = false,
                      val disabledTools: Set<String> = emptySet(), val hasToken: Boolean = false, val allowUnencrypted: Boolean = false,
                      /** How the certificate of this server is trusted; a record without the field is [TlsTrust.SYSTEM]. */
                      val tlsTrust: TlsTrust = TlsTrust.SYSTEM,
                      /** The master lets every call to this server run without a prompt (mcp.call; see [McpAutoApproval]). */
                      val autoApprove: Boolean = false,
                      /** Tools of this server that run without a prompt, by exact name. */
                      val autoApproveTools: Set<String> = emptySet())
    /** [state] is "disabled", "refused", "unreachable" or "enabled"; [retryInSeconds] is set while a server is held back. */
    data class Status(val state: String, val retryInSeconds: Long? = null)
    /** One whole discovery pass waits at most this long; servers that miss it are reported unreachable. */
    internal var discoveryDeadlineMillis = 10_000L
    private val registry = McpRegistryFile(directory)
    private val builtinSettings = BuiltinSettingsFile(directory)
    private val builtinSwitches = BuiltinServiceSwitches(builtinSettings, builtin.permissions)
    init { builtin.switches.switchedOn = builtinSwitches::switchedOn }
    private val cache = mutableMapOf<String, Pair<Long, List<McpClient.Tool>>>()
    /** Resources and prompts of one server, discovered over one session and cached like the tools. */
    internal class Extras(val at: Long, val resources: List<McpClient.Resource>, val prompts: List<McpClient.Prompt>)
    private val extras = mutableMapOf<String, Extras>()
    private val backoff = McpBackoff(clock)
    /** The message of the last failed connection per server, cleared by a success and by a change of its trust setting. */
    private val lastErrors = mutableMapOf<String, String>()
    private var cacheGeneration = 0L

    /** The master's servers, as persisted. The built-in server is not among them: see [all]. */
    @Synchronized fun list(): List<Server> = registry.read()

    /** The built-in server first, then the master's servers: what discovery, the admin page and the name checks use. */
    @Synchronized fun all(): List<Server> = listOf(builtinServer()) + list()

    @Synchronized fun add(name: String, url: String, token: String?, allowUnencrypted: Boolean = false, tlsTrust: TlsTrust = TlsTrust.SYSTEM): Server {
        require(name.matches(Regex("[A-Za-z0-9][A-Za-z0-9 _-]{0,39}"))) { "Name: 1–40 letters, digits, spaces, - or _" }
        val endpoint = McpEndpoint.validated(url); val servers = list(); require(servers.size < 8) { "At most 8 MCP servers" }
        require(all().none { it.name.equals(name, true) } && !BuiltinTools.answersTo(name) && !BuiltinTools.answersTo(name.lowercase())) { "A server with this name exists" }
        val secret = token?.let(McpToken::parse)
        // Refused now rather than at the first call: a token or plain http must never be saved for an endpoint that cannot take it.
        McpEndpoint.requireTransport(endpoint, allowUnencrypted, hasToken = secret != null, tls = tlsTrust)
        val server = Server(UUID.randomUUID().toString(), name, url.trim(), enabled = false, hasToken = secret != null, allowUnencrypted = allowUnencrypted, tlsTrust = tlsTrust)
        // Registry first, like update: a failed token save rolls the registry back instead of orphaning the secret.
        registry.write(servers + server)
        if (tlsTrust.mode != TrustMode.SYSTEM) System.err.println("NodeLLM MCP server added with certificate trust ${tlsTrust.mode.wire}: ${server.id}")
        if (secret != null) try { vault.save("mcp-${server.id}", secret) } catch (error: Exception) { registry.write(servers); throw error }
        return server
    }
    @Synchronized fun update(id: String, enabled: Boolean?, disabledTools: Set<String>?, token: String?, allowUnencrypted: Boolean? = null,
                             tlsTrust: TlsTrust? = null, autoApprove: Boolean? = null, autoApproveTools: Set<String>? = null): Server {
        if (id == BuiltinTools.SERVER_ID) return updateBuiltin(enabled, disabledTools, token, allowUnencrypted, tlsTrust, autoApprove, autoApproveTools)
        val current = list().find { it.id == id } ?: throw NoSuchElementException("MCP server unavailable")
        // null leaves the token alone; blank clears it (hasToken=false); anything else must pass validation before any write.
        val secret = token?.let(McpToken::parse)
        val next = current.copy(enabled = enabled ?: current.enabled, disabledTools = disabledTools ?: current.disabledTools,
            hasToken = if (token == null) current.hasToken else secret != null, allowUnencrypted = allowUnencrypted ?: current.allowUnencrypted,
            tlsTrust = tlsTrust ?: current.tlsTrust, autoApprove = autoApprove ?: current.autoApprove,
            autoApproveTools = autoApproveTools?.let(McpAutoApproval::validated) ?: current.autoApproveTools)
        // A new token or a new trust setting must suit the endpoint. Other changes are never refused here: connecting is what is refused, so withdrawing is always possible.
        val trustChanged = next.tlsTrust != current.tlsTrust
        if (secret != null || trustChanged) McpEndpoint.requireTransport(McpEndpoint.validated(next.url), next.allowUnencrypted, next.hasToken, next.tlsTrust)
        // Registry first: a failed commit leaves the old token; a failed token save restores the old registry.
        val previous = list(); registry.write(previous.map { if (it.id == id) next else it })
        try { if (token != null) vault.save("mcp-$id", secret ?: "") } catch (error: Exception) { registry.write(previous); throw error }
        if (trustChanged) System.err.println("NodeLLM MCP server certificate trust changed to ${next.tlsTrust.mode.wire} for server $id")
        if (trustChanged) lastErrors.remove(id)
        if (token != null || next.enabled != current.enabled || trustChanged) backoff.clear(id)
        cache.remove(id); extras.remove(id); cacheGeneration++; return next
    }
    @Synchronized fun remove(id: String): Boolean {
        require(id != BuiltinTools.SERVER_ID) { "The built-in tools cannot be removed; disable them instead" }
        val servers = list(); if (servers.none { it.id == id }) return false
        registry.write(servers.filter { it.id != id }); cache.remove(id); extras.remove(id); backoff.clear(id); lastErrors.remove(id); cacheGeneration++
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
        val tools = try { connection.use { it.tools() } } catch (error: Exception) {
            recordFailure(id, generation, error, server.tlsTrust)
            // A parser or transport rejection is the server's reply, not a bad setting: it must not read as one.
            throw if (error is IllegalArgumentException) McpExchangeFailed(error) else error
        }
        // An update/remove during the fetch bumps the generation: its stale result must not resurrect the entry.
        synchronized(this) { if (generation == cacheGeneration) { cache[id] = clock() to tools; backoff.clear(id); lastErrors.remove(id) } }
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
    private fun updateBuiltin(enabled: Boolean?, disabledTools: Set<String>?, token: String?, allowUnencrypted: Boolean?, tlsTrust: TlsTrust?,
                              autoApprove: Boolean?, autoApproveTools: Set<String>?): Server {
        require(token == null && allowUnencrypted == null && tlsTrust == null) { "The built-in tools take no token or connection settings" }
        val current = builtinSettings.read()
        builtinSettings.write(current.copy(enabled = enabled ?: current.enabled, disabledTools = disabledTools ?: current.disabledTools,
            autoApprove = autoApprove ?: current.autoApprove, autoApproveTools = autoApproveTools?.let(McpAutoApproval::validated) ?: current.autoApproveTools))
        invalidateBuiltin()
        return builtinServer()
    }
    private fun invalidateBuiltin() { cache.remove(BuiltinTools.SERVER_ID); extras.remove(BuiltinTools.SERVER_ID); cacheGeneration++ }

    /** The built-in tools the master has switched on, with their argument names, for the prompt; empty while the server is off. */
    @Synchronized fun builtinHints(): List<BuiltinToolHint> = builtinSettings.read().takeIf { it.enabled }?.let { settings ->
        BuiltinConnection(builtin, builtinSwitches.switchedOn()).tools().filter { it.name !in settings.disabledTools }
            .map { BuiltinToolHint(it.name, hintArguments(it.schema)) }
            .distinctBy { it.name }.take(BuiltinToolHint.MAXIMUM)
    }.orEmpty()

    /** A schema's argument names for the prompt; those not in "required" carry the optional mark, so a model does not fill them by default. */
    private fun hintArguments(schema: com.google.gson.JsonObject?): List<String> {
        val required = schema?.getAsJsonArray("required")?.map { it.asString }?.toSet().orEmpty()
        return schema?.getAsJsonObject("properties")?.keySet().orEmpty().map { if (it in required) it else it + BuiltinToolHint.OPTIONAL_MARK }
    }

    /** Names of the enabled external servers in master order: the system line names them so the model searches them with mcp.tools. */
    @Synchronized fun enabledExternalNames(): List<String> = list().filter { it.enabled }.map { it.name }

    /** Stored MCP files the node could not read, as texts for the admin page; empty when both read fine. Reading them again here refreshes the state. */
    @Synchronized fun fileProblems(): List<String> { registry.read(); builtinSettings.read(); return listOfNotNull(registry.problem, builtinSettings.problem) }

    /** The Android service switches of the built-in server, for the admin page. */
    @Synchronized fun builtinServices(): List<ServiceState> = builtinSwitches.states()

    /** Turns one service switch on or off. ON without the Android permission changes nothing and returns PERMISSION_NEEDED. */
    @Synchronized fun setBuiltinService(service: BuiltinService, on: Boolean): SwitchChange =
        builtinSwitches.set(service, on).also { if (it == SwitchChange.CHANGED) invalidateBuiltin() }

    /** Called after Android answers the permission request: the switch is ON only if the permission was granted. */
    @Synchronized fun completeBuiltinServiceRequest(service: BuiltinService) { builtinSwitches.completeRequest(service); invalidateBuiltin() }
    private fun builtinServer(): Server = builtinSettings.read().let {
        Server(BuiltinTools.SERVER_ID, BuiltinTools.SERVER_NAME, "", it.enabled, it.disabledTools, autoApprove = it.autoApprove, autoApproveTools = it.autoApproveTools)
    }

    /** Sets or clears one tool's run-without-asking mark. Only the name is checked: whether the server offers the tool is not needed to store the mark. */
    @Synchronized fun setToolAutoApprove(id: String, tool: String, on: Boolean): Server {
        McpAutoApproval.requireToolName(tool)
        require(!(on && isSensitive(id, tool))) { SENSITIVE_REFUSAL }
        val current = all().find { it.id == id } ?: throw NoSuchElementException("MCP server unavailable")
        return update(id, enabled = null, disabledTools = null, token = null,
            autoApproveTools = if (on) current.autoApproveTools + tool else current.autoApproveTools - tool)
    }

    /**
     * Whether the master's settings let one mcp.call run without a prompt: the server is enabled, the tool is not switched off,
     * and the server or this tool is marked. Nothing the server or the model sent is read here.
     */
    @Synchronized fun autoApproves(serverName: String, tool: String): Boolean {
        val server = named(serverName) ?: return false
        // Sensitive built-in tools ignore every stored mark, including marks saved before they became sensitive.
        if (isSensitive(server.id, tool)) return false
        return server.enabled && tool !in server.disabledTools && (server.autoApprove || tool in server.autoApproveTools)
    }

    /** Built-in tools that act on the phone or read private data: they always ask, and the master cannot mark them. */
    fun sensitiveTools(): List<String> = builtin.all().filter { it.service in McpAutoApproval.SENSITIVE_SERVICES }.map { it.name }

    /** Whether a call names a sensitive built-in tool; the single predicate behind [sensitiveTools]. */
    fun isSensitive(serverName: String, tool: String): Boolean = BuiltinTools.answersTo(serverName) && tool in sensitiveTools()

    private fun named(serverName: String): Server? =
        all().find { it.name == serverName || (it.id == BuiltinTools.SERVER_ID && BuiltinTools.answersTo(serverName)) }

    /** [callWithImages] reduced to its text and failure flag, for callers that never show pictures. */
    fun call(serverName: String, tool: String, arguments: JsonObject): Pair<String, Boolean> =
        callWithImages(serverName, tool, arguments).let { it.text to it.failed }

    /** One tool call, or one resource/prompt read through the reserved names; only what the server listed is reachable.
     *  The result keeps the pictures a tool returned; a read never has any. */
    fun callWithImages(serverName: String, tool: String, arguments: JsonObject, abort: McpAbort? = null): McpToolResult {
        val generation = synchronized(this) { cacheGeneration }
        val server = enabledNamed(serverName)
        val read = McpReads.parse(tool, arguments)
        if (read == null) require(tool !in server.disabledTools && offered(server, tool)) { "Tool $tool is not available on $serverName" }
        else require(advertised(server, read)) { "The requested resource or prompt is not listed by $serverName" }
        // A disable/remove during the discovery fetch must win over this in-flight call.
        val current = synchronized(this) { cacheGeneration }
        val now = enabledNamed(serverName)
        require(current == generation && (read != null || tool !in now.disabledTools)) { "MCP server changed: $serverName" }
        return open(now).use { connection -> if (read == null) connection.callWithImages(tool, arguments, abort) else McpToolResult(McpReads.run(connection, read), false) }
    }

    /** The only way to reach a server: the transport its record allows, then the client. A refusal is not an unreachable server. */
    private fun open(server: Server): McpConnection {
        if (server.id == BuiltinTools.SERVER_ID) return BuiltinConnection(builtin, builtinSwitches.switchedOn())
        McpEndpoint.requireTransport(McpEndpoint.validated(server.url), server.allowUnencrypted, server.hasToken, server.tlsTrust)
        return client(server.url, if (server.hasToken) vault.read("mcp-${server.id}") else null, server.tlsTrust)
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
        val server = named(serverName) ?: throw IllegalArgumentException("MCP server unavailable: $serverName")
        require(server.enabled) { "MCP server disabled: ${server.name}" }
        return server
    }

    /** The fixed text for [error], as the admin page shows it for a server with [trust]; the platform's failure kinds are named by the adapter. */
    fun describeFailure(error: Throwable, trust: TlsTrust): String = McpFailureText.describe(error, trust, failures)

    /** The last failed connection's message for the admin page, or null when the last attempt succeeded or none was made. */
    @Synchronized fun lastError(id: String): String? = lastErrors[id]

    @Synchronized internal fun holdUnreachable(id: String) { backoff.hold(id) }
    @Synchronized private fun unavailable(server: Server): McpUnavailable? = if (backoff.remainingMillis(server.id) > 0) McpUnavailable(server.name, secondsLeft(server.id), backoff.refused(server.id)) else null
    @Synchronized internal fun unavailableNotice(id: String, name: String): String = McpUnavailable(name, secondsLeft(id), backoff.refused(id)).message.orEmpty()
    private fun secondsLeft(id: String): Long = (backoff.remainingMillis(id) + 999) / 1000
    private fun recordFailure(id: String, generation: Long, error: Exception, trust: TlsTrust) {
        synchronized(this) {
            if (generation != cacheGeneration) return
            backoff.failed(id, refused = error.message.orEmpty().startsWith("The MCP server refused"))
            lastErrors[id] = McpFailureText.describe(error, trust, failures)
        }
    }
    private companion object { const val TOOL_TTL_MILLIS = 600_000L; const val SENSITIVE_REFUSAL = "This tool acts on your phone or reads private data, so it always asks. It cannot run without asking." }
}

/** The exchange with a server failed in a parser or transport check that reports with IllegalArgumentException; a bad setting is never this. */
internal class McpExchangeFailed(cause: IllegalArgumentException) : IllegalStateException(cause.message, cause)
