package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** Responses API subset: input forms, instructions, usage, incomplete status and stream event order. */
fun main() {
    var reason = FinishReason.STOP
    val seen = mutableListOf<Pair<List<ChatMessage>, GenerationParameters>>()
    val backend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("test", true))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            synchronized(seen) { seen += messages to parameters }; onText("Ciao "); onText("mondo"); return GenerationOutcome(reason, 9, 2)
        }
        override fun close() {}
    }
    val master = Identity("test-master", "native", Role.MASTER, emptySet())
    val keys = KeyRegistry()
    val secret = keys.issue(master, Channel.NATIVE, "sdk", Scopes.user).secret
    JobEngine(PriorityScheduler(QueuePolicy()), backend, keys::active).use { engine ->
        val gateway = Gateway(keys, engine, 5000, limiter = RequestRateLimiter.unlimited())
        fun post(body: String, stream: Boolean = false) = gateway.dispatch("POST", "/v1/responses", "Bearer $secret", "application/json", body.toByteArray(), stream)
        fun json(reply: Reply) = JsonParser.parseString(reply.body).asJsonObject

        val simple = json(post("""{"model":"test","input":"Saluta","instructions":"Sii breve.","max_output_tokens":16}"""))
        check(simple["object"].asString == "response" && simple["status"].asString == "completed") { simple }
        val content = simple.getAsJsonArray("output")[0].asJsonObject.getAsJsonArray("content")[0].asJsonObject
        check(content["type"].asString == "output_text" && content["text"].asString == "Ciao mondo")
        check(simple["usage"].asJsonObject.let { it["input_tokens"].asInt == 9 && it["output_tokens"].asInt == 2 && it["total_tokens"].asInt == 11 })
        val (messages, parameters) = synchronized(seen) { seen.last() }
        check(messages.single().content == "Saluta" && parameters.clientInstructions == "Sii breve." && parameters.maximumTokens == 16)

        val parts = """{"model":"test","input":[{"role":"developer","content":"Rispondi in inglese."},
            {"role":"user","content":[{"type":"input_text","text":"Ciao"}]},{"type":"message","role":"assistant","content":[{"type":"output_text","text":"Hi"}]},
            {"role":"user","content":"Ancora"}]}"""
        check(post(parts).status == 200)
        check(synchronized(seen) { seen.last() }.let { (m, p) -> m.map { it.role } == listOf("user", "assistant", "user") && p.clientInstructions == "Rispondi in inglese." })

        reason = FinishReason.LENGTH
        val cut = json(post("""{"model":"test","input":"Lungo","max_output_tokens":2}"""))
        check(cut["status"].asString == "incomplete" && cut["incomplete_details"].asJsonObject["reason"].asString == "max_output_tokens")
        reason = FinishReason.STOP

        val sse = post("""{"model":"test","input":"Saluta","stream":true}""", stream = true).stream!!.use { it.readBytes().toString(Charsets.UTF_8) }
        val frames = sse.split("\n\n").filter { it.startsWith("event: ") }
        val types = frames.map { it.substringAfter("event: ").substringBefore('\n') }
        check(types.first() == "response.created" && types.last() == "response.completed" && "response.output_text.delta" in types) { types.toString() }
        val deltas = frames.filter { it.startsWith("event: response.output_text.delta") }
            .joinToString("") { JsonParser.parseString(it.substringAfter("data: ")).asJsonObject["delta"].asString }
        check(deltas == "Ciao mondo") { deltas }
        check(types.indexOf("response.output_text.done") < types.indexOf("response.output_item.done"))
        val sequence = frames.map { JsonParser.parseString(it.substringAfter("data: ")).asJsonObject["sequence_number"].asInt }
        check(sequence == sequence.indices.toList()) { sequence.toString() }
        val done = JsonParser.parseString(frames.first { it.startsWith("event: response.output_text.done") }.substringAfter("data: ")).asJsonObject
        check(done["text"].asString == "Ciao mondo")

        for (bad in listOf("""{"model":"test","input":"x","tools":[]}""", """{"model":"test","input":"x","previous_response_id":"resp_1"}""",
            """{"model":"test","input":[{"role":"user","content":[{"type":"input_image","image_url":"https://x"}]}]}""",
            """{"model":"test","input":[{"role":"user","content":"x"},{"role":"system","content":"tardi"}]}""", """{"input":"x"}"""))
            check(post(bad).status == 400) { bad }
    }
    println("Responses checks passed: string and message inputs, instructions/developer, usage, incomplete, ordered stream events, unsupported fields refused")
}
