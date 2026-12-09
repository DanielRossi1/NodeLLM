package nodellm.gateway

import com.google.gson.JsonParser
import java.io.File
import nodellm.core.*

fun main(args: Array<String>) {
    val base = File(args.single())
    val fixtureDir = File(base, "fixtures").also { check(it.mkdir()) }
    val fixture = HybridGgufFixture.write(fixtureDir, "valid-base")
    HybridGgufFixture.write(fixtureDir, "mask-all-recurrent", mapOf("attention.recurrent_layers" to
        HybridGgufFixture.mask(List(24) { true })))
    val directory = File(base, "registry").also { check(it.mkdir()) }
    val model = LocalModel("00000000-0000-4000-8000-000000000001",
        "model-00000000-0000-4000-8000-000000000002.gguf", "Synthetic legacy", fixture.length(),
        "0".repeat(64), ModelDescriptor.inspect(fixture), 1L, descriptorVersion = ModelRegistry.DESCRIPTOR_VERSION)
    val records = com.google.gson.JsonArray().apply { add(com.google.gson.Gson().toJsonTree(model)) }
    records.single().asJsonObject.getAsJsonObject("descriptor").add("hybrid",
        JsonParser.parseString("""{"recurrentLayers":24,"stateBytes":-1}"""))
    File(directory, "library.json").writeText(records.toString())
    val row = records.single().asJsonObject
    fixture.copyTo(File(directory, row.get("fileName").asString))
    val before = directory.listFiles()!!.associate { it.name to it.readBytes().toList() }
    val repository = HybridApiRepository(directory, fixture)
    val fake = FakeControl()
    val control = object : NodeControl by fake { override val modelRepository = repository }
    val keys = KeyRegistry()
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val issued = keys.issue(master, Channel.NATIVE, "client", Scopes.user)
    val queue = QueuePolicy()
    var checks = 0
    fun good(condition: Boolean, message: String) { check(condition) { message }; checks++ }
    val observations = mutableListOf<Map<String, Any?>>()
    JobEngine(PriorityScheduler(queue), null).use { engine ->
        val gateway = Gateway(keys, engine, admin = AdminRoutes(keys, engine, queue, ToolPolicy(), control), limiter = RequestRateLimiter.unlimited())
        val id = row.get("id").asString
        val routes = listOf("GET" to "/api/admin/models", "POST" to "/api/admin/models/$id/memory",
            "POST" to "/api/admin/models/estimate")
        for (mode in repository.modes) {
            repository.mode = mode
            for ((method, path) in routes) {
                val body = when {
                    path.endsWith("/memory") -> """{"contextSize":32768,"kvCache":"F16"}"""
                    path.endsWith("/estimate") -> """{"repository":"fixture","revision":"synthetic","path":"model.gguf","contextSize":32768}"""
                    else -> ""
                }
                val reply = gateway.nativeDispatch(master, method, path, "application/json", body.toByteArray())
                good(reply.status == 200, "$mode $path: ${reply.body}")
                val json = JsonParser.parseString(reply.body).asJsonObject
                val descriptor = when {
                    path == "/api/admin/models" -> json.getAsJsonArray("models").single().asJsonObject.getAsJsonObject("descriptor")
                    path.endsWith("/estimate") -> json.getAsJsonObject("descriptor")
                    else -> null
                }
                descriptor?.let { good(!it.has("hybrid"), "$mode $path leaked runtime-derived hybrid layout") }
                val memory = if (path.endsWith("/memory")) json else json.getAsJsonObject("memory")
                memory?.let {
                    // Only the unknown-layout case stays UNKNOWN; qwen35 layouts are promoted (24 Nov).
                    val unknownLayout = mode == "unknown"
                    good(it.get("kvBytes").isJsonNull == unknownLayout, "$mode KV promotion differs: ${it.get("kvBytes")}")
                    good((it.get("fit").asString == "UNKNOWN") == unknownLayout, "$mode verdict differs: ${it.get("fit")}")
                }
                if (path.endsWith("/memory")) {
                    val automatic = json.getAsJsonObject("automatic")
                    val kv = automatic.get("kvBytes")
                    // with 1 GiB free the model ceiling (32768 here, the engine maximum) fits and is chosen; KV is that context's size.
                    // The legacy record re-derives its recurrent layout from the header, so it equals the fresh read (not all 24 layers).
                    // State rows are 1 + 3 (n_rs_seq snapshots, KvLayout): the fixture has 18 recurrent layers, 18 x 280576 x 4 x 3 = 60604416 bytes extra.
                    val expected = mapOf("fresh" to 483459072L, "recurrent" to 107741184L, "legacy" to 483459072L)
                    if (mode == "unknown") {
                        good(kv.isJsonNull && automatic.get("contextSize").asInt == 8192, "UNKNOWN fallback changed")
                    } else {
                        good(kv.asLong == expected.getValue(mode), "$mode Automatic KV differs: $automatic")
                        good(automatic.get("contextSize").asInt == 32768, "$mode Automatic context differs: $automatic")
                    }
                    observations += mapOf("mode" to mode, "automatic" to automatic)
                }
                val reads = repository.reads
                val remote = gateway.dispatch(method, path, "Bearer ${issued.secret}", "application/json", body.toByteArray())
                good(remote.status == 403 && repository.reads == reads, "External client reached repository")
            }
        }
        good(engine.idle(), "Synthetic engine not idle")
    }
    good(fake.calls.isEmpty(), "Unexpected native control action")
    good(repository.reads == 12, "Unexpected route replay")
    good(directory.listFiles()!!.associate { it.name to it.readBytes().toList() } == before, "Synthetic stored files changed")
    println(com.google.gson.Gson().toJson(mapOf("checks" to checks, "routeCases" to 12, "clientDenials" to 12,
        "observations" to observations, "androidRepositoryExecuted" to false, "phoneActions" to 0,
        "nativeInferences" to 0, "networkCalls" to 0, "productChanged" to false)))
}
