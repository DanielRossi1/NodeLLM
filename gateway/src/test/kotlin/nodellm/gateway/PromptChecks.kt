package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*
import java.io.File

/** Personal prompt library: CRUD, isolation, limits, persistence and presets as overridable defaults. */
fun main() {
    val root = File(System.getProperty("java.io.tmpdir"), "prompt-checks").apply { deleteRecursively(); mkdirs() }
    val seen = mutableListOf<GenerationParameters>()
    val backend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("test", true, contextSize = 2048))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters, cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            synchronized(seen) { seen += parameters }; onText("ok"); return GenerationOutcome(FinishReason.STOP, 1, 1)
        }
        override fun close() {}
    }
    val master = Identity("test-master", "native", Role.MASTER, emptySet())
    val keys = KeyRegistry()
    val anna = keys.issue(master, Channel.NATIVE, "anna", Scopes.user).secret
    val bruno = keys.issue(master, Channel.NATIVE, "bruno", Scopes.user).secret
    JobEngine(PriorityScheduler(QueuePolicy()), backend, keys::active).use { engine ->
        val gateway = Gateway(keys, engine, 5000, prompts = PromptStore(root), limiter = RequestRateLimiter.unlimited())
        fun call(secret: String, method: String, path: String, body: String = "") =
            gateway.dispatch(method, path, "Bearer $secret", "application/json", body.toByteArray())
        fun json(reply: Reply) = JsonParser.parseString(reply.body).asJsonObject
        val created = call(anna, "POST", "/api/prompts", """{"title":"Riassunto","text":"Riassumi in tre punti:","parameters":{"temperature":0.1,"maximumTokens":64}}""")
        check(created.status == 201) { created.body }
        val id = json(created)["id"].asString
        check(json(call(anna, "GET", "/api/prompts")).getAsJsonArray("prompts").size() == 1)
        check(call(bruno, "GET", "/api/prompts/$id").status == 404 && call(bruno, "DELETE", "/api/prompts/$id").status == 404) { "Isolation" }
        check(json(call(bruno, "GET", "/api/prompts")).getAsJsonArray("prompts").isEmpty)
        for (bad in listOf("""{"title":"","text":"x"}""", """{"title":"t","text":"${"x".repeat(8001)}"}""",
            """{"title":"t","text":"x","parameters":{"model":"altro"}}""", """{"title":"t","text":"x","parameters":{"rollingContext":true}}""",
            """{"title":"t","text":"x","priority":"HIGH"}""")) check(call(anna, "POST", "/api/prompts", bad).status == 400) { bad }
        check(call(anna, "PUT", "/api/prompts/$id", """{"title":"Riassunto breve","text":"Riassumi:","parameters":{"temperature":0.2,"maximumTokens":64}}""").status == 200)
        val annaUser = keys.authenticate(anna)!!.userId
        check(PromptStore(root).get(annaUser, id)?.get("title")?.asString == "Riassunto breve") { "Persisted across restart" }
        check(PromptStore(root).get(annaUser, id)?.get("version")?.asLong == 2L && json(created)["version"].asLong == 1L) { "Version grows on every edit" }
        check(call(anna, "POST", "/api/jobs", """{"prompt":"Ciao","preset":"$id","presetVersion":1}""").status == 409) { "Stale preset refused before admission" }
        for (bad in listOf("false", "[]", "null", "\"x\""))
            check(call(anna, "POST", "/api/jobs", """{"prompt":"Ciao","preset":"$id","presetVersion":2,"parameters":$bad}""").status == 400) { "parameters $bad" }
        for (bad in listOf("\"2\"", "2.5", "0", "-1", "9007199254740992", "1e30"))
            check(call(anna, "POST", "/api/jobs", """{"prompt":"Ciao","preset":"$id","presetVersion":$bad}""").status == 400) { "presetVersion $bad" }

        check(call(anna, "POST", "/api/jobs", """{"prompt":"Ciao","preset":"$id","presetVersion":2}""").status == 202)
        check(call(anna, "POST", "/api/jobs", """{"prompt":"Ciao","preset":"$id","parameters":{"temperature":0.9}}""").status == 202)
        check(call(bruno, "POST", "/api/jobs", """{"prompt":"Ciao","preset":"$id"}""").status == 400) { "Another user's preset" }
        val deadline = System.nanoTime() + 5_000_000_000L
        while (synchronized(seen) { seen.size } < 2 && System.nanoTime() < deadline) Thread.sleep(10)
        val (first, second) = synchronized(seen) { seen.toList() }
        check(first.temperature == 0.2 && first.maximumTokens == 64) { first.toString() }
        check(second.temperature == 0.9 && second.maximumTokens == 64) { "Explicit parameters win: $second" }
        check(call(anna, "DELETE", "/api/prompts/$id").status == 200 && call(anna, "GET", "/api/prompts/$id").status == 404)
        repeat(PromptStore.ITEMS) { index -> call(anna, "POST", "/api/prompts", """{"title":"p$index","text":"t"}""").let { reply -> check(reply.status == 201) { "$index: ${reply.status} ${reply.body}" } } }
        check(call(anna, "POST", "/api/prompts", """{"title":"oltre","text":"t"}""").status == 409)
    }
    root.deleteRecursively()
    println("Prompt checks passed: CRUD, per-user isolation, strict fields, persistence, 100-item limit, presets as overridable defaults")
}
