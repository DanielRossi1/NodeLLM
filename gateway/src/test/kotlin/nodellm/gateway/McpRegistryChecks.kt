package nodellm.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import nodellm.core.*

/** MCP registry and model tools with an in-memory connection: tokens, cache, disabled tools, search, calls, admin replies. */
fun main() {
    val secrets = mutableMapOf<String, String>()
    val vault = object : SecretVault {
        override fun read(slot: String) = secrets[slot]
        override fun save(slot: String, secret: String) { if (secret.isBlank()) secrets.remove(slot) else secrets[slot] = secret }
    }
    val opened = mutableListOf<Pair<String, String?>>(); var listings = 0; val calls = mutableListOf<Pair<String, JsonObject>>()
    val connection = object : McpConnection {
        override fun tools(): List<McpClient.Tool> { listings++; return listOf(
            McpClient.Tool("get_weather", "Current weather for a city", JsonParser.parseString("""{"properties":{"city":{"type":"string"}},"required":["city"]}""").asJsonObject),
            McpClient.Tool("delete_all", "Deletes every record", null)) }
        override fun call(name: String, arguments: JsonObject): Pair<String, Boolean> { calls += name to arguments; return "Sunny in ${arguments.get("city").asString}" to false }
    }
    var now = 0L
    val servers = McpServers(null, vault, { now }) { url, token, _ -> opened += url to token; connection }
    val weather = servers.add("weather", "https://mcp.example/mcp", "secret-token-123")
    servers.update(weather.id, true, null, null) // new servers start disabled; the master enables them after review
    check(secrets["mcp-${weather.id}"] == "secret-token-123" && weather.hasToken) { "the token is stored in the vault" }
    check(runCatching { servers.add("weather", "https://other/mcp", null) }.isFailure && runCatching { servers.add("x", "file:///etc/passwd", null) }.isFailure)
    check(runCatching { McpEndpoint.validated("https://user:pass@host/mcp") }.isFailure) { "credentials in URLs are refused" }

    // Discovery is cached for ten minutes; the token reaches the connection, never the listing.
    check(servers.tools(weather.id).size == 2 && servers.tools(weather.id).size == 2 && listings == 1 && opened.single().second == "secret-token-123")
    now += 600_001; servers.tools(weather.id); check(listings == 2)
    servers.update(weather.id, null, setOf("delete_all"), null)
    val found = McpFindTool(servers).execute(Identity("u", "c", Role.USER, Scopes.user), mapOf("query" to "weather in a city")) { false }.output
    check("tool get_weather" in found && "city (string, required)" in found && "delete_all" !in found) { found }

    // Calls: only enabled servers and tools, JSON object arguments; results are data.
    val call = McpCallTool(servers)
    val result = call.execute(Identity("u", "c", Role.USER, Scopes.user), mapOf("server" to "weather", "tool" to "get_weather", "arguments" to """{"city":"Rome"}""")) { false }
    check("Sunny in Rome" in result.output && !result.failed && calls.single().first == "get_weather" && !call.readOnly && McpFindTool(servers).readOnly)
    check(runCatching { call.execute(Identity("u", "c", Role.USER, Scopes.user), mapOf("server" to "weather", "tool" to "delete_all", "arguments" to "{}")) { false } }.isFailure) { "disabled tools are refused" }
    check(runCatching { call.validate(mapOf("server" to "weather", "tool" to "get_weather", "arguments" to "[1]")) }.isFailure)
    check(call.definition.ready && McpFindTool(servers).definition.ready)
    servers.update(weather.id, false, null, null)
    servers.update(BuiltinTools.SERVER_ID, false, null, null)
    check(!call.definition.ready && "Administration" in McpFindTool(servers).definition.reason) { "MCP is not offered without an enabled server" }
    check("No MCP server" in McpFindTool(servers).execute(Identity("u", "c", Role.USER, Scopes.user), mapOf("query" to "*")) { false }.output)

    // Admin replies never contain the token; removal clears it.
    val admin = McpAdminRoutes(servers)
    val listing = admin.handle("GET", "/api/admin/mcp", byteArrayOf())!!
    check(listing.status == 200 && "secret-token-123" !in listing.body && "\"hasToken\":true" in listing.body) { listing.body }
    check(admin.handle("POST", "/api/admin/mcp", """{"name":"bad","url":"ftp://x"}""".toByteArray())!!.status == 400)
    check(admin.handle("DELETE", "/api/admin/mcp/${java.util.UUID.randomUUID()}", byteArrayOf())!!.status == 404)
    check(admin.handle("DELETE", "/api/admin/mcp/${weather.id}", byteArrayOf())!!.status == 200 && secrets.isEmpty() && servers.list().isEmpty())
    // A discovery racing an update must not resurrect the cleared cache entry (generation guard).
    val entered = java.util.concurrent.CountDownLatch(1); val release = java.util.concurrent.CountDownLatch(1); var raceListings = 0
    val blocking = object : McpConnection {
        override fun tools(): List<McpClient.Tool> { entered.countDown(); release.await(5, java.util.concurrent.TimeUnit.SECONDS); raceListings++; return listOf(McpClient.Tool("t", "d", null)) }
        override fun call(name: String, arguments: JsonObject): Pair<String, Boolean> = "ok" to false
    }
    val raceSecrets = mutableMapOf<String, String>()
    val raceVault = object : SecretVault { override fun read(slot: String) = raceSecrets[slot]; override fun save(slot: String, secret: String) { if (secret.isBlank()) raceSecrets.remove(slot) else raceSecrets[slot] = secret } }
    val raceServers = McpServers(null, raceVault, { 0L }) { _, _, _ -> blocking }
    val raceServer = raceServers.add("race", "https://mcp.example/mcp", null)
    val discover = Thread { raceServers.tools(raceServer.id) }.apply { start() }
    check(entered.await(5, java.util.concurrent.TimeUnit.SECONDS)) { "discovery in flight" }
    raceServers.update(raceServer.id, null, null, null)
    release.countDown(); discover.join(5_000); check(!discover.isAlive)
    val fetched = raceListings
    raceServers.tools(raceServer.id)
    check(raceListings == fetched + 1) { "stale discovery did not resurrect the cache" }

    // A tool disabled while a call's discovery fetch is in flight must not execute remotely.
    val disableEntered = java.util.concurrent.CountDownLatch(1); val disableRelease = java.util.concurrent.CountDownLatch(1); var remoteCalls = 0
    val blockingCall = object : McpConnection {
        override fun tools(): List<McpClient.Tool> { disableEntered.countDown(); disableRelease.await(5, java.util.concurrent.TimeUnit.SECONDS); return listOf(McpClient.Tool("t", "d", null)) }
        override fun call(name: String, arguments: JsonObject): Pair<String, Boolean> { remoteCalls++; return "ok" to false }
    }
    val disableServers = McpServers(null, raceVault, { 0L }) { _, _, _ -> blockingCall }
    val disableServer = disableServers.add("disable-race", "https://mcp.example/mcp", null)
    disableServers.update(disableServer.id, true, null, null)
    val callThread = Thread { runCatching { disableServers.call("disable-race", "t", JsonObject()) } }.apply { start() }
    check(disableEntered.await(5, java.util.concurrent.TimeUnit.SECONDS)) { "call discovery in flight" }
    disableServers.update(disableServer.id, null, setOf("t"), null)
    disableRelease.countDown(); callThread.join(5_000); check(!callThread.isAlive)
    check(remoteCalls == 0) { "call disabled during discovery does not execute" }

    // File-backed registry: a failed commit on removal keeps both the server and its token.
    val dir = java.nio.file.Files.createTempDirectory("mcp-registry").toFile()
    try {
        val stored = McpServers(dir, vault) { _, _, _ -> connection }; val kept = stored.add("kept", "https://mcp.example/mcp", "kept-token")
        dir.resolve("servers.partial").resolve("x").mkdirs()
        check(runCatching { stored.remove(kept.id) }.isFailure && secrets["mcp-${kept.id}"] == "kept-token" && stored.list().single().id == kept.id)
        dir.resolve("servers.partial").deleteRecursively(); check(stored.remove(kept.id) && secrets.isEmpty() && McpServers(dir, vault).list().isEmpty())
        // A failed add commit must not orphan the token in the vault.
        dir.resolve("servers.partial").resolve("x").mkdirs()
        check(runCatching { stored.add("orphan", "https://mcp.example/mcp", "orphan-token") }.isFailure && secrets.isEmpty() && stored.list().isEmpty()) { "failed add leaves no vault orphan" }
        dir.resolve("servers.partial").deleteRecursively()
    } finally { dir.deleteRecursively() }
    check(McpClient.bounded(java.io.ByteArrayInputStream(ByteArray(McpClient.MAX_BYTES))).size == McpClient.MAX_BYTES &&
        runCatching { McpClient.bounded(java.io.ByteArrayInputStream(ByteArray(McpClient.MAX_BYTES + 1))) }.isFailure) { "replies are bounded without API 33 calls" }
    check(runCatching { McpClient.bounded(java.io.ByteArrayInputStream(ByteArray(8192)), System.nanoTime() - 1) }.isFailure) { "reply deadline" }
    val manyProps = JsonObject().apply { addProperty("type", "object"); add("required", com.google.gson.JsonArray().apply { add("p0"); add("zz") }); val props = JsonObject(); for (i in 0 until 20) props.add("p$i", JsonObject().apply { addProperty("type", "string") }); add("properties", props) }
    val paged = McpToolPages.list { JsonObject().apply { add("tools", com.google.gson.JsonArray().apply { add(JsonObject().apply { addProperty("name", "t"); add("inputSchema", manyProps) }) }) } }
    check(paged.single().schema?.getAsJsonObject("properties")?.size() == 12) { "schemas trimmed to the consumed properties" }
    check(paged.single().schema?.getAsJsonArray("required")?.size() == 1) { "required trimmed to kept properties" }
    println("MCP registry checks passed: vault tokens, URL validation, cached discovery, disabled tools, search, calls, admin replies without tokens")
}
