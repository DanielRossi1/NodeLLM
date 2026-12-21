package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*
import java.net.URI
import nodellm.android.JavaMcpNetwork
import java.nio.file.Files

/** Learning a certificate for the owner to confirm: the handshake-only probe, the admin route, its limits, and master-only access. */
fun main() {
    val dir = Files.createTempDirectory("mcp-probe").toFile()
    val good = TlsFixtures.certificate(dir, "nas.example")
    val expired = TlsFixtures.certificate(dir, "old.example", startDays = -400)
    val probe = SocketCertificateProbe(JavaMcpNetwork)

    FakeTlsMcpServer(good).use { server ->
        val found = probe.probe(endpoint(server.url))
        check(found.sha256 == good.sha256 && found.selfSigned && found.subject.contains("CN=nas.example") && found.issuer == found.subject) {
            "the probe reports the leaf fingerprint and that it is self-signed: $found"
        }
        check(found.notBefore.isBefore(found.notAfter) && found.view().keys == setOf("sha256", "subject", "issuer", "notBefore", "notAfter", "selfSigned")) { "the view has the documented fields" }
        check(server.requests.get() == 0) { "the probe sends no application data: the server saw ${server.requests.get()} requests" }
    }
    FakeTlsMcpServer(expired).use { server ->
        val found = probe.probe(endpoint(server.url))
        check(found.notAfter.isBefore(java.time.Instant.now()) && found.sha256 == expired.sha256) { "an expired certificate is reported, not refused, by the probe" }
    }

    // The admin route: 200 with the fingerprint, nothing saved, validation before any handshake, and a rate limit.
    val vault = McpMemoryVault()
    val servers = McpServers(null, vault, { 0L }) { _, _, _ -> error("no MCP connection in this check") }.withoutBuiltin()
    var probes = 0
    val counting = CertificateProbe { endpoint -> probes++; probe.probe(endpoint) }
    FakeTlsMcpServer(good).use { server ->
        val routes = McpAdminRoutes(servers, counting, RequestRateLimiter(perMinute = 1, burst = 1))
        val path = "/api/admin/mcp/servers/certificate"
        val learned = routes.handle("POST", path, """{"url":"${server.url}"}""".toByteArray())!!
        check(learned.status == 200 && learned.body.contains("\"sha256\":\"${good.sha256}\"") && learned.body.contains("\"selfSigned\":true")) { learned.body }
        check(servers.list().isEmpty() && vault.secrets.isEmpty()) { "the probe saves and enables nothing" }
        check(server.requests.get() == 0) { "the route sends no HTTP request" }
        check(routes.handle("POST", path, """{"url":"${server.url}"}""".toByteArray())!!.status == 429) { "a second probe inside the minute is rate limited" }
        check(probes == 1) { "the limited call never reaches the handshake" }
    }
    val refused = listOf(
        """{"url":"http://localhost:9/mcp"}""", """{"url":"ftp://files.example/x"}""", """{"url":"https://user:secret@127.0.0.1/mcp"}""",
        """{"url":"https://169.254.1.1/mcp"}""", """{}""", """{"url":"https://127.0.0.1/mcp","extra":true}""", """{"url":42}""",
    )
    refused.forEach { body ->
        val reply = McpAdminRoutes(servers, counting, RequestRateLimiter.unlimited()).handle("POST", "/api/admin/mcp/servers/certificate", body.toByteArray())!!
        check(reply.status == 400) { "refused before any handshake: $body -> ${reply.status} ${reply.body}" }
    }
    check(probes == 1) { "refused input never reaches the handshake" }
    check(McpAdminRoutes(servers, counting, RequestRateLimiter.unlimited()).handle("POST", "/api/admin/mcp/servers/certificate",
        """{"url":"http://localhost:9/mcp"}""".toByteArray())!!.body.contains("https://")) { "a plain http refusal says what to use" }
    val closed = McpAdminRoutes(servers, probe = { throw java.net.ConnectException("refused") }, probeLimiter = RequestRateLimiter.unlimited())
        .handle("POST", "/api/admin/mcp/servers/certificate", """{"url":"https://127.0.0.1:1/mcp"}""".toByteArray())!!
    check(closed.status == 502 && closed.body.contains("MCP_UNREACHABLE")) { "an unreachable address is a 502 with the reason: ${closed.body}" }

    // Through the gateway: the master may learn a certificate; a client key is refused before the route runs.
    val keys = KeyRegistry(); val queue = QueuePolicy(keys::priority); val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
    val control = ProbeControl(servers)
    JobEngine(PriorityScheduler(queue), null).use { engine ->
        val gateway = Gateway(keys, engine, admin = AdminRoutes(keys, engine, queue, ToolPolicy(), control, certificateProbe = SocketCertificateProbe(nodellm.android.JavaMcpNetwork)), limiter = RequestRateLimiter.unlimited())
        val issued = gateway.nativeDispatch(master, "POST", "/api/admin/clients", "application/json",
            """{"userId":"lan-client","priority":"HIGH","maximumTokens":256,"dailyTokenLimit":1000,"expiresAt":0}""".toByteArray())
        check(issued.status == 201) { issued.body }
        val clientKey = JsonParser.parseString(issued.body).asJsonObject["secret"].asString
        val body = """{"url":"https://127.0.0.1:1/mcp"}""".toByteArray()
        check(gateway.dispatch("POST", "/api/admin/mcp/servers/certificate", "Bearer $clientKey", "application/json", body).status == 403) { "a client key is refused" }
        FakeTlsMcpServer(good).use { server ->
            val learned = gateway.nativeDispatch(master, "POST", "/api/admin/mcp/servers/certificate", "application/json", """{"url":"${server.url}"}""".toByteArray())
            check(learned.status == 200 && learned.body.contains(good.sha256)) { "the master learns the fingerprint through the gateway: ${learned.status}" }
        }
    }
    // Name lookup is bounded: a lookup that never answers is abandoned at the deadline instead of holding the request.
    val neverResolves = SocketCertificateProbe(timeoutMillis = 300, resolver = BoundedHostResolver(300) { Thread.sleep(10_000); error("never reached") })
    val started = System.nanoTime()
    val lookupFailure = runCatching { neverResolves.probe(endpoint("https://slow.example:443/mcp")) }.exceptionOrNull()
    val elapsedMillis = (System.nanoTime() - started) / 1_000_000
    check(lookupFailure is HostLookupTimeout && elapsedMillis < 5_000) { "a stuck lookup times out: $lookupFailure after $elapsedMillis ms" }
    // Lookups share a fixed pool: hung lookups keep their slots, and a lookup beyond the pool is refused at once, not queued.
    val release = java.util.concurrent.CountDownLatch(1)
    val hung = BoundedHostResolver(100) {
        // Like a native lookup, a hung call ignores interruption until it is released.
        while (release.count > 0) runCatching { release.await() }
        listOf("127.0.0.1")
    }
    try {
        repeat(BoundedHostResolver.MAXIMUM_CONCURRENT_LOOKUPS) { attempt ->
            val failure = runCatching { hung.resolve("hung$attempt.example") }.exceptionOrNull()
            check(failure is HostLookupTimeout) { "a hung lookup times out: $failure" }
        }
        val refusedStarted = System.nanoTime()
        val saturated = runCatching { hung.resolve("one-more.example") }.exceptionOrNull()
        val refusedMillis = (System.nanoTime() - refusedStarted) / 1_000_000
        check(saturated is HostLookupTimeout && refusedMillis < 100) { "a lookup beyond the pool is refused at once: $saturated after $refusedMillis ms" }
    } finally {
        release.countDown()
    }
    // Wait until the released lookups free their slots before the next lookup relies on the shared pool.
    val freeAgain = System.nanoTime() + 5_000_000_000L
    while (runCatching { BoundedHostResolver(1_000) { listOf("127.0.0.1") }.resolve("ready.example") }.isFailure && System.nanoTime() < freeAgain) Thread.sleep(10)

    // The same bounded resolver still reaches a server by its name when the lookup answers in time.
    FakeTlsMcpServer(good).use { server ->
        val port = URI(server.url).port
        val byName = SocketCertificateProbe(nodellm.android.JavaMcpNetwork, resolver = BoundedHostResolver(2_000) { listOf("127.0.0.1") })
        check(byName.probe(endpoint("https://nas.example:$port/mcp")).sha256 == good.sha256) { "a prompt lookup reaches the server" }
    }

    println("MCP certificate probe checks passed: fingerprint without application data, nothing saved, validation before handshake, rate limit, master-only route")
}

private fun endpoint(url: String): ProbeEndpoint = URI(url).let { ProbeEndpoint(it.host, it.port) }

private class ProbeControl(private val servers: McpServers) : NodeControl {
    override val mcpServers: McpServers get() = servers
    override fun snapshot() = mapOf("model" to "fixture")
    override fun configureEngine(contextSize: Int, threads: Int) {}
    override fun setSystemPrompt(prompt: String) {}
    override fun setPort(port: Int) {}
    override fun setSearchKey(secret: String) {}
    override fun pickModel() {}
    override fun reloadModel() {}
}
