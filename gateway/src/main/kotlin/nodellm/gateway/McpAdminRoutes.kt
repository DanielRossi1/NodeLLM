package nodellm.gateway

import com.google.gson.JsonObject

/**
 * Master-only MCP server management (reached through AdminRoutes, native channel only). Tokens are write-only.
 * [requestPermission] asks the phone to show the Android permission prompt of a service switched on without its permission.
 *
 * Routes:
 * - GET /api/admin/mcp: {servers, fileProblems}: fileProblems lists stored files the node could not read (empty when fine); the servers, each with "tlsTrust" = {"mode":"system"|"userCa"} or {"mode":"pinned","sha256":"<hex>"}.
 * - POST /api/admin/mcp {name, url, token?, allowUnencrypted?, tlsTrust?}: 201 with the record; tlsTrust defaults to system.
 * - PUT /api/admin/mcp/{id} {enabled?, disabledTools?, token?, allowUnencrypted?, tlsTrust?, autoApprove?, autoApproveTools?}: changes only
 *   the given fields. autoApprove runs every call to the server without a prompt; autoApproveTools names the tools that do.
 * - PUT /api/admin/mcp/{id}/tools/{tool} {autoApprove}: marks or clears one tool (built-in id "builtin" or a server id).
 * - POST /api/admin/mcp/servers/certificate {url}: 200 {sha256, subject, issuer, notBefore, notAfter, selfSigned}. It opens one
 *   TLS handshake to an https:// address, sends no request and saves nothing; the owner confirms the fingerprint before pinning.
 *   It is limited to a few calls a minute (429 otherwise).
 */
internal class McpAdminRoutes(private val servers: McpServers?,
                              private val probe: CertificateProbe = SocketCertificateProbe(),
                              private val probeLimiter: RequestRateLimiter = sharedProbeLimiter,
                              private val requestPermission: (BuiltinService) -> Unit = { throw NodeBusy("Android permissions are requested only on the phone") }) {
    fun handle(method: String, path: String, body: ByteArray): Reply? {
        if (path != "/api/admin/mcp" && !path.startsWith("/api/admin/mcp/")) return null
        val registry = servers ?: return Reply.error(503, "MCP_UNAVAILABLE", "MCP is unavailable on this node.")
        val parts = path.removePrefix("/api/admin/mcp").trim('/').split('/').filter { it.isNotEmpty() }
        return try {
            when {
                parts.isEmpty() && method == "GET" -> Reply.json(200, mapOf("servers" to registry.all().map { view(registry, it) }, "fileProblems" to registry.fileProblems()))
                parts.isEmpty() && method == "POST" -> {
                    val fields = JsonFields(body, setOf("name", "url"), setOf("token", "allowUnencrypted", "tlsTrust"))
                    Reply.json(201, view(registry, registry.add(fields.string("name", 40), fields.string("url", 2048), if (fields.has("token")) fields.string("token", 512) else null,
                        allowUnencrypted = flag(fields.data, "allowUnencrypted") ?: false, tlsTrust = TlsTrust.fromJson(fields.data.get("tlsTrust")))))
                }
                parts.size == 1 && method == "PUT" -> {
                    if (parts[0] != BuiltinTools.SERVER_ID) java.util.UUID.fromString(parts[0])
                    val data = JsonInput.objectFrom(body)
                    require(data.keySet().all { it in setOf("enabled", "disabledTools", "token", "allowUnencrypted", "tlsTrust", "autoApprove", "autoApproveTools") })
                    val enabled = flag(data, "enabled")
                    val disabled = data.get("disabledTools")?.asJsonArray?.map { require(it.isJsonPrimitive && it.asJsonPrimitive.isString); it.asString.take(64) }?.toSet()
                    val token = data.get("token")?.also { require(it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString.length <= 512) }?.asString
                    val trust = if (data.has("tlsTrust")) TlsTrust.fromJson(data.get("tlsTrust")) else null
                    val autoTools = data.get("autoApproveTools")?.also { require(it.isJsonArray) { "autoApproveTools must be a list of tool names" } }
                        ?.asJsonArray?.map { require(it.isJsonPrimitive && it.asJsonPrimitive.isString) { "Tool names are strings" }; it.asString }?.toSet()
                    Reply.json(200, view(registry, registry.update(parts[0], enabled, disabled, token, flag(data, "allowUnencrypted"), trust,
                        autoApprove = flag(data, "autoApprove"), autoApproveTools = autoTools)))
                }
                parts.size == 3 && parts[0] == BuiltinTools.SERVER_ID && parts[1] == "services" && method == "PUT" -> serviceSwitch(registry, parts[2], body)
                parts.size == 3 && parts[1] == "tools" && method == "PUT" -> toolAutoApprove(registry, parts[0], parts[2], body)
                parts == listOf("servers", "certificate") && method == "POST" -> probeCertificate(registry, body)
                parts.size == 1 && method == "DELETE" -> if (registry.remove(parts[0])) Reply.json(200, mapOf("deleted" to true)) else Reply.error(404, "NOT_FOUND", "MCP server unavailable.")
                parts.size == 2 && parts[1] == "tools" && method == "POST" -> Reply.json(200, mapOf("tools" to reaching(registry, registry.list().find { it.id == parts[0] }?.tlsTrust ?: TlsTrust.SYSTEM) { registry.tools(parts[0], refresh = true) }
                    .map { mapOf("name" to it.name, "description" to it.description) }))
                else -> Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported.")
            }
        } catch (error: NoSuchElementException) { Reply.error(404, "NOT_FOUND", error.message ?: "MCP server unavailable.") }
        catch (error: IllegalArgumentException) { Reply.error(400, "INVALID_MCP", error.message ?: "Invalid MCP settings.") }
        catch (error: NodeBusy) { Reply.error(409, "NODE_BUSY", error.message ?: "The node is busy.") }
        catch (error: McpUnreachable) { Reply.error(502, "MCP_UNREACHABLE", "Could not reach the MCP server: ${error.text}") }
        // Anything else is not the server's doing, and its message is not shown: it could carry a path, a URL or a server's words.
        catch (error: Exception) { Reply.error(500, "MCP_FAILED", "The request could not be completed.") }
    }

    /** A failure of the exchange with the server, worded by [McpFailureText]; the raw message is never copied into the reply. */
    private class McpUnreachable(val text: String) : RuntimeException(text)

    /**
     * Runs [block], which talks to a server. A missing server, a busy node and a rejected setting keep their own replies; every
     * other failure, including a parser or transport error that is an IllegalArgumentException, is the server's reply and becomes
     * an [McpUnreachable] with the fixed text for it.
     */
    private fun <T> reaching(registry: McpServers, trust: TlsTrust, block: () -> T): T = try { block() }
        catch (error: NoSuchElementException) { throw error }
        catch (error: NodeBusy) { throw error }
        catch (error: IllegalArgumentException) { throw error }
        catch (error: Exception) { throw McpUnreachable(registry.describeFailure(error, trust)) }

    /**
     * One Android service switch. ON without the permission asks the phone and answers 202: the switch changes only when Android
     * answers, and the page reloads on that event. Unknown service names are 404; the body takes only "enabled".
     */
    private fun serviceSwitch(registry: McpServers, wireName: String, body: ByteArray): Reply {
        val service = BuiltinService.named(wireName) ?: return Reply.error(404, "NOT_FOUND", "Unknown built-in service.")
        val data = JsonInput.objectFrom(body); require(data.keySet().all { it == "enabled" })
        val on = flag(data, "enabled") ?: throw IllegalArgumentException("enabled must be true or false")
        if (registry.setBuiltinService(service, on) == SwitchChange.PERMISSION_NEEDED) {
            requestPermission(service)
            return Reply.json(202, mapOf("state" to "permission-requested", "services" to services(registry)))
        }
        return Reply.json(200, mapOf("services" to services(registry)))
    }

    /** Marks or clears one tool's run-without-asking setting; the body takes only "autoApprove". The tool name is checked by the registry. */
    private fun toolAutoApprove(registry: McpServers, id: String, tool: String, body: ByteArray): Reply {
        if (id != BuiltinTools.SERVER_ID) java.util.UUID.fromString(id)
        val data = JsonInput.objectFrom(body); require(data.keySet() == setOf("autoApprove"))
        val on = flag(data, "autoApprove") ?: throw IllegalArgumentException("autoApprove must be true or false")
        return Reply.json(200, view(registry, registry.setToolAutoApprove(id, tool, on)))
    }

    /**
     * Reads the certificate of an https:// address for the owner to confirm. The URL goes through the same validation as a server
     * record; a plain http address has no certificate to learn, so it is refused with the reason.
     */
    private fun probeCertificate(registry: McpServers, body: ByteArray): Reply {
        val endpoint = McpEndpoint.validated(JsonFields(body, setOf("url"), maximumBytes = 4096).string("url", 2048))
        require(endpoint.scheme == "https") { "The certificate can be read only from an https:// address. Plain http has no certificate to trust." }
        probeLimiter.take(PROBE_BUCKET)?.let { return Reply.rateLimited(it) }
        return Reply.json(200, reaching(registry, TlsTrust.SYSTEM) { probe.probe(ProbeEndpoint(endpoint.host, endpoint.port)).view() })
    }

    /** The record the master sees: never the token, plus the health state the page shows; the built-in server adds its service switches. */
    private fun view(registry: McpServers, server: McpServers.Server): Map<String, Any?> {
        val status = registry.status(server)
        return mapOf("id" to server.id, "name" to server.name, "url" to server.url, "enabled" to server.enabled,
            "disabledTools" to server.disabledTools.toList(), "hasToken" to server.hasToken, "allowUnencrypted" to server.allowUnencrypted,
            "tlsTrust" to server.tlsTrust.view(), "autoApprove" to server.autoApprove, "autoApproveTools" to server.autoApproveTools.filterNot { registry.isSensitive(server.id, it) }.sorted(),
            "sensitiveTools" to if (server.id == BuiltinTools.SERVER_ID) registry.sensitiveTools() else emptyList<String>(),
            "state" to status.state, "retryInSeconds" to status.retryInSeconds, "lastError" to registry.lastError(server.id),
            "services" to if (server.id == BuiltinTools.SERVER_ID) services(registry) else emptyList<Map<String, Any?>>())
    }

    private fun services(registry: McpServers): List<Map<String, Any?>> = registry.builtinServices().map { state ->
        mapOf("id" to state.service.wireName, "label" to state.service.label, "description" to state.service.description,
            "enabled" to state.enabled, "permissionGranted" to state.permissionGranted, "requestDenied" to state.requestDenied)
    }

    private fun flag(data: JsonObject, key: String): Boolean? = data.get(key)?.also { require(it.isJsonPrimitive && it.asJsonPrimitive.isBoolean) { "$key must be true or false" } }?.asBoolean

    companion object {
        private const val PROBE_BUCKET = "certificate-probe"
        /** Shared by every request: AdminRoutes builds a new McpAdminRoutes per call. Six probes a minute, bursts of three. */
        private val sharedProbeLimiter = RequestRateLimiter(perMinute = 6, burst = 3)
    }
}
