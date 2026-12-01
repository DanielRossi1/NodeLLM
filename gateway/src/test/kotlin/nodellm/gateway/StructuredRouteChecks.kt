package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** HTTP contract of structured output: grammar reaches the runtime, refusals are 400 with the schema code. */
fun main() {
    var received = ""
    val backend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("test", true))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            received = parameters.structuredGrammar
            onText("""{"city":"Roma"}""")
            return GenerationOutcome(FinishReason.STOP, 7, 5)
        }
        override fun close() {}
    }
    val master = Identity("test-master", "native", Role.MASTER, emptySet())
    val keys = KeyRegistry()
    val secret = keys.issue(master, Channel.NATIVE, "sdk", Scopes.user).secret
    JobEngine(PriorityScheduler(QueuePolicy()), backend, keys::active).use { engine ->
        val gateway = Gateway(keys, engine, 10_000, limiter = RequestRateLimiter.unlimited())
        fun post(path: String, body: String) = gateway.dispatch("POST", path, "Bearer $secret", "application/json", body.toByteArray(), false)
        fun error(reply: Reply) = JsonParser.parseString(reply.body).asJsonObject.get("error")?.asJsonObject

        val schema = """{"type":"object","properties":{"city":{"type":"string"}},"required":["city"]}"""
        val chat = post("/v1/chat/completions", """{"model":"test","messages":[{"role":"user","content":"x"}],
            "response_format":{"type":"json_schema","json_schema":{"name":"city","schema":$schema}}}""")
        check(chat.status == 200) { chat.body }
        check(received.startsWith("answer ::= j-n") && received.contains("\"\\\"city\\\"\"")) { received }
        val content = JsonParser.parseString(chat.body).asJsonObject.getAsJsonArray("choices")[0].asJsonObject
            .getAsJsonObject("message").get("content").asString
        check(content == """{"city":"Roma"}""") { content }

        check(post("/v1/chat/completions", """{"model":"test","messages":[{"role":"user","content":"x"}],"response_format":{"type":"json_object"}}""").status == 200)
        check(received == JsonGrammar.anyObject()) { "json_object must use the fixed object grammar" }
        check(post("/v1/chat/completions", """{"model":"test","messages":[{"role":"user","content":"x"}],"response_format":{"type":"text"}}""").status == 200)
        check(received.isEmpty()) { "text keeps generation unconstrained" }

        val refused = post("/v1/chat/completions", """{"model":"test","messages":[{"role":"user","content":"x"}],
            "response_format":{"type":"json_schema","json_schema":{"name":"a","schema":{"type":"string","pattern":"^a"}}}}""")
        check(refused.status == 400 && error(refused)?.get("code")?.asString == "UNSUPPORTED_SCHEMA_KEYWORD") { refused.body }
        check(error(refused)?.get("message")?.asString?.contains("pattern") == true) { refused.body }
        val unknown = post("/v1/chat/completions", """{"model":"test","messages":[{"role":"user","content":"x"}],"response_format":{"type":"grammar"}}""")
        check(unknown.status == 400 && error(unknown)?.get("code")?.asString == "UNSUPPORTED_RESPONSE_FORMAT") { unknown.body }

        val responses = post("/v1/responses", """{"model":"test","input":"x","text":{"format":{"type":"json_schema","name":"city","schema":$schema}}}""")
        check(responses.status == 200 && received.startsWith("answer ::= j-n")) { responses.body }
        val bad = post("/v1/responses", """{"model":"test","input":"x","text":{"format":{"type":"json_schema","name":"c","schema":{"type":"integer","minimum":0}}}}""")
        check(bad.status == 400 && error(bad)?.get("code")?.asString == "UNSUPPORTED_SCHEMA_KEYWORD") { bad.body }
    }
    println("structured route checks passed")
}
