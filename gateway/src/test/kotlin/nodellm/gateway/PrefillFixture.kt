package nodellm.gateway

import com.google.gson.*
import nodellm.core.*
import java.util.concurrent.atomic.AtomicInteger

internal data class PrefillCase(val name: String, val chunks: List<String>, val expected: String,
    val high: Boolean = true, val low: Boolean = false, val effort: String = "high",
    val finish: FinishReason = FinishReason.STOP, val stop: String? = null, val fail: Boolean = false)

internal data class PrefillReply(val status: Int, val text: String, val events: List<JsonObject>, val calls: Int)

/** Actual API formats and queue with a synthetic backend; no server, native model or persistent workspace. */
internal fun prefillReply(test: PrefillCase, kind: String, stream: Boolean): PrefillReply {
    val calls = AtomicInteger()
    val backend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true,
            prefilledReasoning = test.high, prefilledReasoningLow = test.low))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            calls.incrementAndGet(); check(parameters.thinkingEffort == test.effort)
            if (test.fail) error("Synthetic backend fault")
            test.chunks.forEach { if (!cancelled()) onText(it) }
            return GenerationOutcome(test.finish, 7, 3)
        }
        override fun close() {}
    }
    val keys = KeyRegistry()
    val master = Identity("fixture-master", "native", Role.MASTER, emptySet())
    val key = keys.issue(master, Channel.NATIVE, "fixture-client", Scopes.user)
    val identity = keys.authenticate(key.secret)!!
    return JobEngine(PriorityScheduler(QueuePolicy()), backend, keys::active).use { engine ->
        val router = ChatCompletions(engine, 5000, personalize = { _, request ->
            request.copy(parameters = request.parameters.copy(thinkingEffort = test.effort)) })
        val api = when (kind) {
            "messages" -> ChatCompletions.Messages
            "responses" -> ChatCompletions.Responses
            else -> ChatCompletions.Chat
        }
        val data = JsonObject().apply {
            addProperty("model", "fixture"); addProperty("stream", stream)
            if (kind == "responses") addProperty("input", "fixture")
            else add("messages", JsonParser.parseString("""[{"role":"user","content":"fixture"}]"""))
            if (kind == "messages") addProperty("max_tokens", 32)
            if (stream && kind == "chat") add("stream_options", JsonObject().apply { addProperty("include_usage", true) })
            test.stop?.let { stop ->
                check(kind != "responses")
                add(if (kind == "messages") "stop_sequences" else "stop", JsonArray().apply { add(stop) })
            }
        }
        val reply = router.handle("POST", identity, "application/json", data.toString().toByteArray(), true, api)
        val raw = reply.stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: reply.body
        val events = if (stream) raw.lineSequence().filter { it.startsWith("data: {") }
            .map { JsonParser.parseString(it.removePrefix("data: ")).asJsonObject }.toList()
            else listOf(JsonParser.parseString(raw).asJsonObject)
        val text = if (!stream && reply.status != 200) "" else if (stream) events.mapNotNull { e -> when (kind) {
            "chat" -> e["choices"]?.asJsonArray?.firstOrNull()?.asJsonObject?.get("delta")?.asJsonObject?.get("content")?.asString
            "messages" -> e["delta"]?.asJsonObject?.get("text")?.asString
            else -> if (e["type"]?.asString == "response.output_text.delta") e["delta"]?.asString else null
        } }.joinToString("") else events.single().let { e -> when (kind) {
            "chat" -> e["choices"].asJsonArray[0].asJsonObject["message"].asJsonObject["content"].asString
            "messages" -> e["content"].asJsonArray[0].asJsonObject["text"].asString
            else -> e["output"].asJsonArray[0].asJsonObject["content"].asJsonArray[0].asJsonObject["text"].asString
        } }
        PrefillReply(reply.status, text, events, calls.get())
    }
}

internal fun prefillUsage(result: PrefillReply, failed: Boolean) {
    val final = mutableListOf<JsonObject>()
    fun walk(e: JsonElement, initial: Boolean) {
        if (e.isJsonObject) {
            val obj = e.asJsonObject
            obj["usage"]?.takeIf { it.isJsonObject }?.asJsonObject?.let { usage ->
                if (initial) check(usage["input_tokens"].asInt == 0 && usage["output_tokens"].asInt == 0)
                else final.add(usage)
            }
            obj.entrySet().forEach { walk(it.value, initial) }
        } else if (e.isJsonArray) e.asJsonArray.forEach { walk(it, initial) }
    }
    result.events.forEach { walk(it, it["type"]?.asString == "message_start") }
    if (failed) check(final.isEmpty()) else {
        check(final.isNotEmpty())
        final.forEach { usage ->
            check((usage["input_tokens"] ?: usage["prompt_tokens"]).asInt == 7)
            check((usage["output_tokens"] ?: usage["completion_tokens"]).asInt == 3)
        }
    }
}
