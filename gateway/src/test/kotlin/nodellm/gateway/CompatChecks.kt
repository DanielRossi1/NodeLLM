package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/** Stop sequences, include_usage, Messages API and x-api-key on the shared completion path. */
fun main() {
    val filter = StopFilter(listOf("FINE", "STOP"))
    check(filter.accept("Ciao FI") == "Ciao" && filter.accept("NE resto") == " " && filter.matched == "FINE" && filter.accept("dopo") == "")
    val emoji = StopFilter(listOf("xy"))
    check(emoji.accept("a\uD83D") == "a" && emoji.accept("\uDE80b") == "🚀" && emoji.finish() == "b")
    check(StopFilter(listOf("B", "AB")).run { accept("xAB") == "x" && matched == "AB" })
    check(runCatching { StopFilter(listOf("1", "2", "3", "4", "5")) }.isFailure && runCatching { StopFilter(listOf("")) }.isFailure)

    var cancelledSeen = false
    var awaitCancel = true
    var reason = FinishReason.STOP
    val backend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("test", true))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            for ((index, chunk) in listOf("Uno ", "due ", "FI", "NE tre ", "quattro").withIndex()) {
                // After the stop sequence is complete, wait for the gateway to cancel this job.
                val deadline = System.nanoTime() + 3_000_000_000L
                while (awaitCancel && index == 4 && !cancelled() && System.nanoTime() < deadline) Thread.sleep(5)
                if (cancelled()) { cancelledSeen = true; return GenerationOutcome(FinishReason.CANCELLED, 7, 3) }
                onText(chunk)
            }
            return GenerationOutcome(reason, 7, 5)
        }
        override fun close() {}
    }
    val master = Identity("test-master", "native", Role.MASTER, emptySet())
    val keys = KeyRegistry()
    val secret = keys.issue(master, Channel.NATIVE, "sdk", Scopes.user).secret
    JobEngine(PriorityScheduler(QueuePolicy()), backend, keys::active).use { engine ->
        val gateway = Gateway(keys, engine, 10_000, limiter = RequestRateLimiter.unlimited())
        fun post(path: String, body: String, auth: String? = "Bearer $secret", stream: Boolean = false) =
            gateway.dispatch("POST", path, auth, "application/json", body.toByteArray(), stream)
        fun read(reply: Reply) = reply.stream!!.use { it.readBytes().toString(Charsets.UTF_8) }
        fun json(reply: Reply) = JsonParser.parseString(reply.body).asJsonObject

        val stopped = json(post("/v1/chat/completions", """{"model":"test","messages":[{"role":"user","content":"x"}],"stop":["FINE"]}"""))
        val choice = stopped.getAsJsonArray("choices")[0].asJsonObject
        check(choice["message"].asJsonObject["content"].asString == "Uno due " && choice["finish_reason"].asString == "stop") { stopped }
        check(cancelledSeen) { "A matched stop sequence must cancel the generation" }
        check(stopped["usage"].asJsonObject["completion_tokens"].asInt == 3)
        awaitCancel = false

        val sse = read(post("/v1/chat/completions", """{"model":"test","stream":true,"stream_options":{"include_usage":true},"messages":[{"role":"user","content":"x"}]}""", stream = true))
        val frames = sse.split("\n\n").filter { it.startsWith("data: {") }.map { JsonParser.parseString(it.removePrefix("data: ")).asJsonObject }
        check(frames.last().getAsJsonArray("choices").isEmpty && frames.last()["usage"].asJsonObject["total_tokens"].asInt == 12) { sse }
        check(sse.trimEnd().endsWith("data: [DONE]"))
        check(post("/v1/chat/completions", """{"model":"test","stream_options":{"include_usage":true},"messages":[{"role":"user","content":"x"}]}""").status == 400)
        check(post("/v1/chat/completions", """{"model":"test","stop":["a","b","c","d","e"],"messages":[{"role":"user","content":"x"}]}""").status == 400)

        val messagesBody = """{"model":"test","max_tokens":32,"system":[{"type":"text","text":"Sii breve."}],"messages":[{"role":"user","content":[{"type":"text","text":"Ciao"}]}]}"""
        val message = json(post("/v1/messages", messagesBody, auth = Gateway.credential(null, secret)))
        check(message["type"].asString == "message" && message["stop_reason"].asString == "end_turn" && message["role"].asString == "assistant") { message }
        check(message.getAsJsonArray("content")[0].asJsonObject["text"].asString == "Uno due FINE tre quattro")
        check(message["usage"].asJsonObject.let { it["input_tokens"].asInt == 7 && it["output_tokens"].asInt == 5 })
        val sequence = json(post("/v1/messages", """{"model":"test","max_tokens":32,"stop_sequences":["tre"],"messages":[{"role":"user","content":"Ciao"}]}"""))
        check(sequence["stop_reason"].asString == "stop_sequence" && sequence["stop_sequence"].asString == "tre")
        reason = FinishReason.LENGTH
        check(json(post("/v1/messages", """{"model":"test","max_tokens":5,"messages":[{"role":"user","content":"Ciao"}]}"""))["stop_reason"].asString == "max_tokens")
        reason = FinishReason.STOP
        val events = read(post("/v1/messages", """{"model":"test","max_tokens":32,"stream":true,"messages":[{"role":"user","content":"Ciao"}]}""", stream = true))
            .split("\n\n").filter { it.startsWith("event: ") }.map { it.substringAfter("event: ").substringBefore('\n') }
        check(events.first() == "message_start" && events[1] == "content_block_start" && events.takeLast(3) == listOf("content_block_stop", "message_delta", "message_stop")
            && "content_block_delta" in events) { events.toString() }
        check(post("/v1/messages", """{"model":"test","max_tokens":8,"messages":[{"role":"user","content":[{"type":"image","source":{}}]}]}""").status == 400)
        check(post("/v1/messages", """{"model":"test","messages":[{"role":"user","content":"Ciao"}]}""").status == 400) { "max_tokens is required" }
        check(post("/v1/messages", """{"model":"test","max_tokens":8,"messages":[{"role":"user","content":"Ciao"}]}""", auth = null).status == 401)
        check(Gateway.credential("Bearer a", "b") == "Bearer a" && Gateway.credential(null, "b") == "Bearer b" && Gateway.credential(null, null) == null)
    }
    println("Compatibility checks passed: stop sequences across chunks/surrogates with cancellation, include_usage, Messages API/stream/stop/max_tokens, x-api-key")
}
