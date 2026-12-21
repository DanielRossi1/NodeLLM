package nodellm.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpServer
import nodellm.android.JavaMcpNetwork
import nodellm.core.Decision
import nodellm.core.Identity
import nodellm.core.Role
import nodellm.core.Scopes
import nodellm.core.ToolPolicy
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocketFactory

/** Regressions for the MCP and network review: each section names the behaviour it pins. */
fun main() {
    proxyPathDoesNotResolveLocally()
    allAddressesAreTried()
    sensitiveCallsStillAskUnderAllow()
    damagedBuiltinSettingsFailSafe()
    probeUsesTheAppTlsSetupAndRefusesProxies()
    adminFailuresAreWordedByTheGateway()
    specificFailureTexts()
    lateSendTimerDoesNothing()
    cancellationAndOverallDeadline()
    sharedTlsContextIsCached()
    smallRequestIsOneWrite()
    cancelledTimersLeaveTheQueue()
    taggedPhotosAreAlwaysTurnedUpright()
    externalServerCannotBeNamedBuiltin()
    sessionIdComesOnlyFromSuccess()
    println("MCP hardening checks passed: proxy lookup, multi-address connect, sensitive consent, damaged settings, probe, admin replies, failure texts, send timer race, cancel and deadline, context cache, single write, timer queue, reserved name, session id")
}

private fun network(lookup: (String) -> List<String>, proxy: Boolean = false) = object : McpNetworkPort by JavaMcpNetwork {
    override fun lookup(host: String): List<String> = lookup(host)
    override fun usesProxy(url: String): Boolean = proxy
}

private fun okServer(): HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
    createContext("/mcp") { exchange -> exchange.requestBody.readBytes(); exchange.sendResponseHeaders(200, 2); exchange.responseBody.use { it.write("ok".toByteArray()) } }
    start()
}

private fun post(transport: HttpMcpTransport, url: String, connect: Int = 2_000) =
    transport.exchange(McpHttpRequest("POST", url, emptyMap(), "hello".toByteArray(), connect, 2_000))

// 1. With a proxy the target is the proxy's to resolve: a name only the proxy knows must not fail locally.
private fun proxyPathDoesNotResolveLocally() {
    val server = okServer()
    try {
        val lookups = CopyOnWriteArrayList<String>()
        val transport = HttpMcpTransport(network = network({ host -> lookups += host; throw java.net.UnknownHostException(host) }, proxy = true))
        post(transport, "http://127.0.0.1:${server.address.port}/mcp").use { check(it.status == 200) { "the proxy path answers" } }
        check(lookups.isEmpty()) { "no local lookup on the proxy path: $lookups" }
        val direct = HttpMcpTransport(network = network({ host -> lookups += host; throw java.net.UnknownHostException(host) }))
        check(runCatching { post(direct, "http://127.0.0.1:${server.address.port}/mcp") }.exceptionOrNull() is java.net.UnknownHostException) { "the direct path still resolves" }
    } finally { server.stop(0) }
}

// 2. Every address of a host is tried in order within one connect timeout; a TLS failure is not retried on another address.
private fun allAddressesAreTried() {
    val server = okServer()
    try {
        val attempts = CopyOnWriteArrayList<String>()
        val flaky = object : McpNetworkPort by JavaMcpNetwork {
            override fun lookup(host: String) = listOf("192.0.2.1", "192.0.2.2", "127.0.0.1")
            override fun connect(address: String, port: Int, connectTimeoutMillis: Int, readTimeoutMillis: Int, tls: McpTlsRequest?): McpSocket {
                attempts += address
                if (address == "192.0.2.1") throw ConnectException("unreachable")
                if (address == "192.0.2.2") { Thread.sleep(connectTimeoutMillis.toLong()); throw java.net.SocketTimeoutException("blackholed") }
                return JavaMcpNetwork.connect(address, port, connectTimeoutMillis, readTimeoutMillis, tls)
            }
        }
        val started = System.nanoTime()
        post(HttpMcpTransport(network = flaky), "http://dual-stack.invalid:${server.address.port}/mcp", connect = 4_000).use { check(it.status == 200) { "the third address answers" } }
        check(attempts == listOf("192.0.2.1", "192.0.2.2", "127.0.0.1")) { "addresses are tried in order: $attempts" }
        val elapsed = (System.nanoTime() - started) / 1_000_000
        check(elapsed < 4_000) { "the attempts share one connect timeout of 4 s, took $elapsed ms" }

        val tlsAttempts = CopyOnWriteArrayList<String>()
        val refused = object : McpNetworkPort by JavaMcpNetwork {
            override fun lookup(host: String) = listOf("192.0.2.1", "127.0.0.1")
            override fun connect(address: String, port: Int, connectTimeoutMillis: Int, readTimeoutMillis: Int, tls: McpTlsRequest?): McpSocket {
                tlsAttempts += address; throw SSLHandshakeException("bad certificate")
            }
        }
        check(runCatching { post(HttpMcpTransport(network = refused), "https://dual-stack.invalid:1/mcp") }.exceptionOrNull() is SSLHandshakeException) { "the TLS failure is reported" }
        check(tlsAttempts == listOf("192.0.2.1")) { "a TLS failure ends the search: $tlsAttempts" }
        val real = JavaMcpNetwork.lookup("localhost")
        check(real.isNotEmpty() && real.size <= McpNetworkPort.MAXIMUM_ADDRESSES && real.distinct() == real) { "the adapter returns a bounded list without repeats: $real" }
    } finally { server.stop(0) }
}

// 3. The master's ALLOW for mcp.call does not skip the prompt of a sensitive built-in call, marked or not.
private fun sensitiveCallsStillAskUnderAllow() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    fun call(tool: String, mode: String = "policy") = ToolRun(master, "mcp.call", mapOf("server" to "builtin", "tool" to tool, "arguments" to "{}"), 1000, mode)
    val sensitive: (ToolRun) -> Boolean = { it.arguments["tool"] == "camera_capture" }
    val marked: (ToolRun) -> Boolean = { it.arguments["tool"] == "camera_capture" }
    val allow = ToolPolicy(mapOf("mcp.call" to Decision.ALLOW))
    for (mode in listOf("policy", "auto_allowed", "auto_read")) {
        val unmarked = call("camera_capture", mode)
        ToolConsent.admit(unmarked, allow, 1000, { false }, sensitive)
        check(unmarked.state == "WAITING_APPROVAL") { "ALLOW + unmarked camera asks in mode $mode" }
        val withMark = call("camera_capture", mode)
        ToolConsent.admit(withMark, allow, 1000, marked, sensitive)
        check(withMark.state == "WAITING_APPROVAL" && !withMark.standingApproval && !ToolConsent.permits(withMark, allow, 1001, marked, sensitive)) { "ALLOW + marked camera still asks in mode $mode" }
        val ordinary = call("sensors_read", mode)
        ToolConsent.admit(ordinary, allow, 1000, { false }, sensitive)
        check((ordinary.state == "QUEUED") == (mode != "auto_read")) { "an ordinary tool under ALLOW is not held back in mode $mode" }
    }
    val denied = call("camera_capture")
    check(runCatching { ToolConsent.admit(denied, ToolPolicy(mapOf("mcp.call" to Decision.DENY)), 1000, marked, sensitive) }.exceptionOrNull() is ToolDenied) { "DENY still wins over the mark" }
    val approved = call("camera_capture")
    ToolConsent.admit(approved, allow, 1000, { false }, sensitive)
    ToolConsent.approve(approved, allow, 1000)
    check(ToolConsent.permits(approved, allow, 1001, { false }, sensitive)) { "the master's explicit approval lets it run" }
}

// 4. A damaged builtin.json reads as the last good copy, and with none as "server off", never as the defaults.
private fun damagedBuiltinSettingsFailSafe() {
    val dir = Files.createTempDirectory("builtin-damage").toFile()
    val file = BuiltinSettingsFile(dir)
    val chosen = BuiltinSettingsFile.Settings(enabled = true, disabledTools = setOf("camera_capture"), services = setOf("sms"), autoApprove = false, autoApproveTools = setOf("sensors_read"))
    file.write(chosen)
    java.io.File(dir, "builtin.json").writeText("{ not json")
    check(file.read() == chosen) { "a damaged file reads as the last good copy: ${file.read()}" }
    check(file.problem != null && file.problem!!.contains("last good copy")) { "the master is told: ${file.problem}" }
    java.io.File(dir, "builtin.good").delete()
    val unknown = file.read()
    check(unknown == BuiltinSettingsFile.UNKNOWN && !unknown.enabled && unknown.services.isEmpty()) { "with no good copy the server reads as off: $unknown" }
    check(file.problem != null && file.problem!!.contains("switched off")) { "the notice says so: ${file.problem}" }
    val servers = McpServers(dir, McpMemoryVault(), { 0L }, client = { _, _, _ -> error("unused") })
    check(servers.all().first { it.id == BuiltinTools.SERVER_ID }.let { !it.enabled } && servers.fileProblems().isNotEmpty()) { "the registry shows the built-in server off, with the notice" }
    servers.update(BuiltinTools.SERVER_ID, enabled = true, disabledTools = null, token = null)
    check(servers.fileProblems().isEmpty() && file.read().enabled) { "the master's save replaces the damaged file" }
}

// 5. The certificate probe uses the app's TLS setup and the ASCII name, and refuses to run behind a proxy.
private fun probeUsesTheAppTlsSetupAndRefusesProxies() {
    var factory: SSLSocketFactory? = null
    var sni: String? = null
    var lookedUp: String? = null
    val recording = object : McpNetworkPort by JavaMcpNetwork {
        override fun handshake(address: String, port: Int, timeoutMillis: Int, factory: SSLSocketFactory, serverName: String): List<java.security.cert.X509Certificate> {
            sni = serverName; throw IOException("stop here")
        }
        override fun tlsSocketFactory(delegate: SSLSocketFactory, setup: (javax.net.ssl.SSLSocket) -> Unit): SSLSocketFactory = JavaMcpNetwork.tlsSocketFactory(delegate, setup).also { factory = it }
    }
    runCatching { SocketCertificateProbe(recording, resolver = { host -> lookedUp = host; listOf("127.0.0.1") }).probe(ProbeEndpoint("bücher.example", 443)) }
    check(sni == "xn--bcher-kva.example" && lookedUp == "xn--bcher-kva.example") { "SNI and the lookup use punycode: $sni / $lookedUp" }
    check(factory != null) { "the handshake goes through the port's configured socket factory" }

    val proxied = object : McpNetworkPort by JavaMcpNetwork { override fun usesProxy(url: String) = true }
    val failure = runCatching { SocketCertificateProbe(proxied).probe(ProbeEndpoint("nas.example", 443)) }.exceptionOrNull()
    check(failure is McpSafeFailure && failure.message!!.startsWith("Certificate check can't go through a proxy")) { "a proxy gets a clear error: $failure" }
    val servers = McpServers(null, McpMemoryVault(), { 0L }, client = { _, _, _ -> error("unused") })
    val reply = McpAdminRoutes(servers, SocketCertificateProbe(proxied), RequestRateLimiter.unlimited()).handle("POST", "/api/admin/mcp/servers/certificate", """{"url":"https://nas.example/mcp"}""".toByteArray())!!
    check(reply.status == 502 && reply.body.contains("Certificate check can\\u0027t go through a proxy")) { "the admin route says it: ${reply.status} ${reply.body}" }
}

// 6. The admin routes word failures with the gateway's fixed texts; a parser error from the server is not a bad setting.
private fun adminFailuresAreWordedByTheGateway() {
    class Failing(val error: () -> Exception) : McpConnection {
        override fun tools(): List<McpClient.Tool> = throw error()
        override fun call(name: String, arguments: JsonObject) = throw error()
    }
    for ((label, error) in listOf<Pair<String, () -> Exception>>("parser" to { IllegalArgumentException("secret-token-123 in a server reply") },
        "transport" to { IllegalStateException("MCP error: secret-token-123") }, "io" to { IOException("/data/user/0/secret-path") })) {
        val servers = McpServers(null, McpMemoryVault(), { 0L }) { _, _, _ -> Failing(error) }
        val id = servers.add("lab", "http://127.0.0.1:9/mcp", null, allowUnencrypted = true).id
        val reply = McpAdminRoutes(servers).handle("POST", "/api/admin/mcp/$id/tools", ByteArray(0))!!
        check(reply.status == 502 && reply.body.contains("MCP_UNREACHABLE")) { "$label failure is a 502, not a 400: ${reply.status} ${reply.body}" }
        check(!reply.body.contains("secret")) { "$label: no raw message in the reply: ${reply.body}" }
    }
    val servers = McpServers(null, McpMemoryVault(), { 0L }) { _, _, _ -> error("unused") }
    val bad = McpAdminRoutes(servers).handle("POST", "/api/admin/mcp", """{"name":"!!","url":"http://x"}""".toByteArray())!!
    check(bad.status == 400) { "a bad setting is still a 400: ${bad.status}" }
}

// 7. Oversized replies and server errors have their own safe texts.
private fun specificFailureTexts() {
    val large = McpFailureText.describe(IllegalStateException("MCP reply exceeds 1 MiB"), TlsTrust.SYSTEM)
    check(large.contains("larger") && !large.contains("could not be reached")) { "reply too large: $large" }
    val server = McpFailureText.describe(IllegalStateException("MCP error: token=abc123 leaked"), TlsTrust.SYSTEM)
    check(server.contains("reported an error") && !server.contains("abc123")) { "server error is worded without its text: $server" }
}

// 8. A timer that fires after the send completed changes nothing; one that fires first still times the send out.
private fun lateSendTimerDoesNothing() {
    var fire: () -> Unit = {}
    val aborted = AtomicInteger()
    val arm: (Long, () -> Unit) -> (() -> Unit) = { _, task -> fire = task; {} }
    check(McpSendDeadline.guard(1_000, { aborted.incrementAndGet() }, arm) { "sent" } == "sent") { "a completed send returns its result" }
    fire()
    Thread.sleep(100)
    check(aborted.get() == 0) { "a late fire must not close the connection of a request that was sent" }
    val early = runCatching { McpSendDeadline.guard(1_000, { aborted.incrementAndGet() }, arm) { fire(); Thread.sleep(100); "returned" } }.exceptionOrNull()
    check(early is McpSendTimeout) { "a fire during the send is a timeout: $early" }
}

// 9. One overall deadline per call, and cancelling closes the connection.
private fun cancellationAndOverallDeadline() {
    val calls = AtomicInteger()
    val slow = object : McpTransport {
        override fun exchange(request: McpHttpRequest): McpHttpResponse {
            calls.incrementAndGet(); Thread.sleep(400)
            check(request.readTimeoutMillis <= 700 && request.connectTimeoutMillis <= 700) { "timeouts are cut to the time left" }
            val body = if (request.body!!.decodeToString().contains("initialize")) """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18"}}""" else ""
            return McpHttpResponse(if (body.isEmpty()) 202 else 200, mapOf("content-type" to "application/json"), body.byteInputStream())
        }
    }
    val failure = runCatching { McpClient("http://127.0.0.1:9/mcp", null, 600, slow, overallMillis = 700).callWithImages("t", JsonObject()) }.exceptionOrNull()
    check(failure is McpCallTimeout && calls.get() == 2) { "the third stage is refused once the overall time is spent: $failure after ${calls.get()} exchanges" }
    check(McpFailureText.describe(failure!!, TlsTrust.SYSTEM) == "The server did not answer in time.") { "worded as a timeout" }

    val blocked = CountDownLatch(1)
    val closed = CountDownLatch(1)
    val hanging = object : McpTransport {
        override fun exchange(request: McpHttpRequest): McpHttpResponse {
            request.abort!!.onCancel { closed.countDown() }
            blocked.countDown(); closed.await(); throw IOException("Socket closed")
        }
    }
    val abort = McpAbort()
    var outcome: Throwable? = null
    val worker = Thread { outcome = runCatching { McpClient("http://127.0.0.1:9/mcp", null, 30_000, hanging).callWithImages("t", JsonObject(), abort) }.exceptionOrNull() }
    worker.start()
    check(blocked.await(2, TimeUnit.SECONDS)) { "the exchange started" }
    abort.cancel()
    worker.join(3_000)
    check(!worker.isAlive && outcome is McpCallCancelled) { "cancelling ends the call at once: $outcome" }

    // Through mcp.call: the run's cancelled callback reaches the connection.
    val seen = CountDownLatch(1)
    val connection = object : McpConnection {
        override fun tools() = listOf(McpClient.Tool("slow", "", null))
        override fun call(name: String, arguments: JsonObject) = "x" to false
        override fun callWithImages(name: String, arguments: JsonObject, abort: McpAbort?): McpToolResult {
            abort!!.onCancel { seen.countDown() }; seen.await(5, TimeUnit.SECONDS); throw McpCallCancelled()
        }
    }
    val servers = McpServers(null, McpMemoryVault(), { 0L }) { _, _, _ -> connection }
    val id = servers.add("lab", "http://127.0.0.1:9/mcp", null, allowUnencrypted = true).id
    servers.update(id, true, null, null)
    val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
    Thread { Thread.sleep(300); cancelled.set(true) }.start()
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val started = System.nanoTime()
    runCatching { McpCallTool(servers).execute(master, mapOf("server" to "lab", "tool" to "slow", "arguments" to "{}")) { cancelled.get() } }
    check((System.nanoTime() - started) / 1_000_000 < 3_000 && seen.count == 0L) { "mcp.call propagates the cancellation" }
}

// 11. One SSL context per trust setting; a new pin is a new entry and the user's CAs are read again after their lifetime.
private fun sharedTlsContextIsCached() {
    val reads = AtomicInteger()
    val source = UserCertificateSource { reads.incrementAndGet(); emptyList() }
    val first = McpTlsConnection.socketFactory(TlsTrust(TrustMode.USER_CA), source, JavaMcpNetwork)
    val second = McpTlsConnection.socketFactory(TlsTrust(TrustMode.USER_CA), source, JavaMcpNetwork)
    check(first === second && reads.get() == 1) { "the user-CA context is built once: ${reads.get()} reads" }
    val saved = McpTlsConnection.userCertificateLifetimeNanos
    try {
        McpTlsConnection.userCertificateLifetimeNanos = 0
        McpTlsConnection.socketFactory(TlsTrust(TrustMode.USER_CA), source, JavaMcpNetwork)
        check(reads.get() == 2) { "an expired entry reads the certificates again" }
    } finally { McpTlsConnection.userCertificateLifetimeNanos = saved }
    val pinA = TlsTrust(TrustMode.PINNED, "a".repeat(64)); val pinB = TlsTrust(TrustMode.PINNED, "b".repeat(64))
    val a1 = McpTlsConnection.socketFactory(pinA, source, JavaMcpNetwork)
    check(a1 === McpTlsConnection.socketFactory(pinA, source, JavaMcpNetwork)) { "a pin is cached" }
    check(a1 !== McpTlsConnection.socketFactory(pinB, source, JavaMcpNetwork)) { "a changed pin is a different context" }
}

// 11. A small request leaves in one write, head and body together.
private fun smallRequestIsOneWrite() {
    val writes = CopyOnWriteArrayList<Int>()
    val recording = object : McpNetworkPort by network({ listOf("127.0.0.1") }) {
        override fun connect(address: String, port: Int, connectTimeoutMillis: Int, readTimeoutMillis: Int, tls: McpTlsRequest?): McpSocket = object : McpSocket {
            override val input: InputStream = "HTTP/1.1 204 No Content\r\n\r\n".byteInputStream()
            override val output: OutputStream = object : OutputStream() {
                override fun write(b: Int) { writes += 1 }
                override fun write(b: ByteArray, off: Int, len: Int) { writes += len }
            }
            override fun close() {}
        }
    }
    HttpMcpTransport(network = recording).exchange(McpHttpRequest("POST", "http://a.example/mcp", emptyMap(), "hello".toByteArray(), 1_000, 1_000)).close()
    check(writes.size == 1 && writes.single() > "hello".length) { "head and body in one write: $writes" }
}

// 12. Cancelled timers leave the queue at once.
private fun cancelledTimersLeaveTheQueue() {
    val timer = StreamWatch::class.java.getDeclaredField("timer").apply { isAccessible = true }.get(StreamWatch) as java.util.concurrent.ScheduledThreadPoolExecutor
    repeat(500) { StreamWatch.after(600_000) {}.cancel(false) }
    check(timer.queue.size < 5) { "cancelled entries are removed: ${timer.queue.size} left" }
}

// 13. A small JPEG that carries an orientation tag is turned too: a vision model reads pixels, not tags.
private fun taggedPhotosAreAlwaysTurnedUpright() {
    val limit = 3_000_000
    check(!nodellm.android.PhotoOrientation.plan(1, 500_000, limit).reencode) { "an untagged small photo passes through untouched" }
    check(!nodellm.android.PhotoOrientation.plan(0, 500_000, limit).reencode) { "a missing tag passes through" }
    for (tag in 2..8) {
        val plan = nodellm.android.PhotoOrientation.plan(tag, 500_000, limit)
        check(plan.reencode && !plan.upright.isIdentity && plan.scale == 1f) { "tag $tag on a small photo is turned, not halved: $plan" }
    }
    check(nodellm.android.PhotoOrientation.uprightFor(6) == nodellm.android.PhotoOrientation.Upright(90, false)) { "tag 6 is a quarter turn" }
    check(nodellm.android.PhotoOrientation.plan(1, 4_000_000, limit).let { it.reencode && it.scale == 0.5f }) { "a large photo is halved" }
}

// 14. A server called "builtin" would be shadowed by the built-in tools, so the name is refused.
private fun externalServerCannotBeNamedBuiltin() {
    val servers = McpServers(null, McpMemoryVault(), { 0L }) { _, _, _ -> error("unused") }
    for (name in listOf("builtin", "BUILTIN", "Builtin", "Built-in tools", "built-in TOOLS")) {
        check(runCatching { servers.add(name, "https://example.com/mcp", null) }.exceptionOrNull() is IllegalArgumentException) { "the name '$name' is refused" }
    }
    check(servers.add("builtin-like", "https://example.com/mcp", null).name == "builtin-like") { "a different name is fine" }
}

// 15. Only a successful answer may set the session id.
private fun sessionIdComesOnlyFromSuccess() {
    val seen = CopyOnWriteArrayList<String?>()
    val failures = AtomicInteger()
    val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    server.createContext("/mcp") { exchange ->
        val body = JsonParser.parseString(exchange.requestBody.readBytes().decodeToString()).asJsonObject
        val id = body.get("id")?.asInt
        fun send(status: Int, json: String?, session: String? = null) {
            session?.let { exchange.responseHeaders.add("Mcp-Session-Id", it) }
            exchange.responseHeaders.add("Content-Type", "application/json")
            val bytes = (json ?: "").toByteArray()
            exchange.sendResponseHeaders(status, if (json == null) -1 else bytes.size.toLong())
            if (json != null) exchange.responseBody.use { it.write(bytes) } else exchange.close()
        }
        when (body.get("method").asString) {
            "initialize" -> send(200, """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-06-18"}}""", "good")
            "notifications/initialized" -> send(202, null)
            else -> { seen += exchange.requestHeaders.getFirst("Mcp-Session-Id"); if (failures.getAndIncrement() == 0) send(500, "boom", "evil") else send(200, """{"jsonrpc":"2.0","id":$id,"result":{"tools":[]}}""") }
        }
    }
    server.start()
    try {
        val client = McpClient("http://127.0.0.1:${server.address.port}/mcp", null, 2_000, HttpMcpTransport(network = JavaMcpNetwork))
        check(runCatching { client.tools() }.isFailure) { "the first listing fails with HTTP 500" }
        client.tools()
        check(seen == listOf("good", "good")) { "the id of the failed answer was not adopted: $seen" }
    } finally { server.stop(0) }
}
