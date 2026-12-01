package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** BUG-031: Messages API requests with prompt-caching hints are served (hints ignored), malformed hints still rejected. */
fun main() {
    var seen: List<ChatMessage> = emptyList()
    val backend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("test", true))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome { seen = messages; onText("Ciao"); return GenerationOutcome(FinishReason.STOP, 5, 1) }
        override fun close() {}
    }
    val master = Identity("test-master", "native", Role.MASTER, emptySet())
    val keys = KeyRegistry(); val secret = keys.issue(master, Channel.NATIVE, "sdk", Scopes.user).secret
    JobEngine(PriorityScheduler(QueuePolicy()), backend, keys::active).use { engine ->
        val gateway = Gateway(keys, engine, 10_000, limiter = RequestRateLimiter.unlimited())
        fun post(body: String) = gateway.dispatch("POST", "/v1/messages", Gateway.credential(null, secret), "application/json", body.toByteArray(), false)
        fun request(hint: String) = """{"model":"test","max_tokens":32,"system":[{"type":"text","text":"Be brief.","cache_control":$hint}],""" +
            """"messages":[{"role":"user","content":[{"type":"text","text":"Long shared context","cache_control":$hint},{"type":"text","text":"Ciao"}]}]}"""
        val plain = post("""{"model":"test","max_tokens":32,"system":[{"type":"text","text":"Be brief."}],"messages":[{"role":"user","content":[{"type":"text","text":"Long shared context"},{"type":"text","text":"Ciao"}]}]}""")
        check(plain.status == 200); val reference = seen
        for (hint in listOf("""{"type":"ephemeral"}""", """{"type":"ephemeral","ttl":"1h"}""")) {
            val reply = post(request(hint))
            check(reply.status == 200 && JsonParser.parseString(reply.body).asJsonObject.getAsJsonArray("content")[0].asJsonObject["text"].asString == "Ciao") { reply.body }
            check(seen == reference) { "the hint never changes what the model receives" }
        }
        // Malformed hints and other block fields keep the strict 400.
        for (bad in listOf("""{"type":"persistent"}""", """{"type":"ephemeral","ttl":"2d"}""", """{"type":"ephemeral","extra":1}""", "true"))
            check(post(request(bad)).status == 400) { bad }
        check(post("""{"model":"test","max_tokens":32,"messages":[{"role":"user","content":[{"type":"text","text":"x","citations":[]}]}]}""").status == 400)
    }
    println("Messages API cache_control checks passed: hints accepted and ignored, same prompt, malformed hints and other fields rejected")
}
