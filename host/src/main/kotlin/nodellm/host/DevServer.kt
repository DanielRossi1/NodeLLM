package nodellm.host

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import nodellm.core.*
import nodellm.gateway.Gateway
import nodellm.gateway.JobEngine
import nodellm.gateway.WebAssets
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit


fun main(arguments: Array<String>) {
    val config = HostConfig.parse(arguments)
    check(Files.isRegularFile(config.root.resolve("web/index.html"))) { "Workspace assets missing" }
    val address = InetSocketAddress(config.bind, config.port)
    check(address.address.isLoopbackAddress) { "Development server binds to loopback only; LAN needs Android/TLS adapter" }
    val master = Identity("development-master", "native", Role.MASTER, emptySet())
    val registry = KeyRegistry()
    val key = registry.issue(master, Channel.NATIVE, "development-user",
        setOf("inference:submit", "jobs:read", "jobs:cancel"))
    AtomicFiles.write(config.root.resolve("build/dev-user-key"), key.secret, private = true)
    val engine = JobEngine(PriorityScheduler(QueuePolicy()), if (config.fixtureModel) FixtureModel else null)
    val workspace = nodellm.gateway.UserWorkspace(config.root.resolve("build/users").toFile())
    val skills = HostSkills.routes(config.root, workspace)
    val speech = HostSpeech.service(config, engine)
    val tts = HostTts.service(config, engine)
    val api = ApiRoutes(Gateway(registry, engine, workspace = workspace, tools = HostSkills.broker(skills),
        skillContext = { identity, selected -> skills.index(identity, selected) }, skills = skills, speech = speech, tts = tts))
    val server = HttpServer.create(address, 16)
    val pool = ThreadPoolExecutor(8, 8, 30, TimeUnit.SECONDS, ArrayBlockingQueue(32),
        ThreadPoolExecutor.AbortPolicy())
    server.executor = pool
    val authority = "${config.bind}:${server.address.port}"
    server.createContext("/") { exchange ->
        try { route(exchange, authority, config, api) }
        catch (_: Exception) {
            runCatching { Responses.error(exchange, 500, "INTERNAL_ERROR", "Internal node error.") }
        } finally { exchange.close() }
    }
    Runtime.getRuntime().addShutdownHook(Thread {
        server.stop(0); pool.shutdownNow(); engine.close(); speech.close(); tts.close()
        Files.deleteIfExists(config.root.resolve("build/dev-user-key"))
        Files.deleteIfExists(config.root.resolve("build/dev-address"))
    })
    server.start()
    val url = "http://$authority"
    AtomicFiles.write(config.root.resolve("build/dev-address"), url)
    println("NodeLLM development workspace: $url")
    println("Development user key: build/dev-user-key (local file; never logged)")
}

private fun route(exchange: HttpExchange, authority: String, config: HostConfig, api: ApiRoutes) {
    if (exchange.requestHeaders.getFirst("Host") != authority) {
        Responses.error(exchange, 403, "HOST_REJECTED", "Host non autorizzato."); return
    }
    val origin = exchange.requestHeaders.getFirst("Origin")
    if (origin != null && origin != "http://$authority") {
        Responses.error(exchange, 403, "ORIGIN_REJECTED", "Origine non autorizzata."); return
    }
    val path = exchange.requestURI.path
    if (path.startsWith("/api/") || path.startsWith("/v1/") || path == "/mcp") {
        api.handle(exchange); return
    }
    if (path == "/health" && exchange.requestMethod == "GET") {
        Responses.json(exchange, 200, mapOf("status" to "development", "runtimeReady" to false)); return
    }
    val file = WebAssets.files[path]
    if (file == null || exchange.requestMethod != "GET") {
        Responses.error(exchange, 404, "NOT_FOUND", "Risorsa non disponibile."); return
    }
    val type = WebAssets.type(file)
    Responses.send(exchange, 200, Files.readAllBytes(config.root.resolve("web/$file")), type)
}
