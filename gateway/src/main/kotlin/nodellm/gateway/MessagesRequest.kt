package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

/** Text subset of the Messages API, mapped onto the same GenerationRequest as Chat Completions. */
object MessagesRequest {
    private val fields = setOf("model", "max_tokens", "messages", "system", "temperature", "top_p", "top_k",
        "stop_sequences", "stream", "metadata")

    /** [counting] serves /v1/messages/count_tokens: max_tokens is optional there, since no output is generated. */
    fun parse(body: ByteArray, counting: Boolean = false): CompletionRequest {
        require(body.size <= 65_536)
        val data = JsonInput.objectFrom(body)
        Field.onlyKeys(data, fields)
        val model = Field.nonBlank(data.get("model"), "model")
        val maximum = data.get("max_tokens") ?: if (counting) JsonPrimitive(1)
            else throw InvalidField("\"max_tokens\" is required: the maximum number of output tokens.")
        Field.number(maximum, "max_tokens")
        data.get("metadata")?.let { Field.onlyKeys(Field.obj(it, "metadata"), setOf("user_id")) }
        val stream = data.get("stream")?.let { Field.boolean(it, "stream") } ?: false
        val messages = JsonArray()
        data.get("system")?.let { messages.add(message("system", text(it, "system"))) }
        val conversation = Field.array(data.get("messages"), "messages")
        for (value in conversation) {
            val turn = value.takeIf { it.isJsonObject }?.asJsonObject
                ?: throw InvalidField("Each message must be an object with \"role\" and \"content\".")
            if (turn.keySet() != setOf("role", "content")) throw InvalidField("Each message accepts only \"role\" and \"content\".")
            val role = Field.string(turn.get("role"), "messages[].role")
            if (role !in setOf("user", "assistant"))
                throw InvalidField("messages[].role must be \"user\" or \"assistant\"; put instructions in \"system\".")
            messages.add(message(role, text(turn.get("content"), "messages[].content")))
        }
        val parameters = JsonObject().apply {
            add("maximumTokens", maximum)
            for ((source, target) in PARAMETERS) data.get(source)?.let { add(target, it) }
        }
        val stops = data.get("stop_sequences")?.let { CompletionRequest.stops(Field.array(it, "stop_sequences")) } ?: emptyList()
        StopFilter.validate(stops)
        val internal = JsonObject().apply { addProperty("model", model); add("messages", messages); add("parameters", parameters) }
        val names = SamplingJson.publicNames(data, PARAMETERS + ("max_tokens" to "maximumTokens"))
        return CompletionRequest(GenerationRequest.parse(internal.toString().toByteArray(), names), stream, stops)
    }

    private val PARAMETERS = mapOf("temperature" to "temperature", "top_p" to "topP", "top_k" to "topK")

    /** A string, or text blocks only: images, documents and tool blocks are rejected. */
    private fun text(value: JsonElement?, name: String): String {
        if (value == null) throw InvalidField("\"$name\" is required.")
        if (value.isJsonPrimitive) return Field.string(value, name)
        val blocks = Field.array(value, name)
        if (blocks.size() !in 1..64) throw InvalidField("\"$name\" must have 1 to 64 text blocks.")
        return blocks.joinToString("\n") { block ->
            val fields = block.takeIf { it.isJsonObject }?.asJsonObject
                ?: throw InvalidField("\"$name\" blocks must be objects with \"type\": \"text\" and \"text\".")
            if (fields.keySet() !in textKeys || fields.get("type")?.takeIf { it.isJsonPrimitive }?.asString != "text")
                throw InvalidField("\"$name\" blocks must be {\"type\": \"text\", \"text\": \"...\"}; images, documents and tool blocks are not supported.")
            fields.get("cache_control")?.let(::cacheHint)
            Field.string(fields.get("text"), "$name[].text")
        }
    }
    private val textKeys = setOf(setOf("type", "text"), setOf("type", "text", "cache_control"))
    /** Prompt-caching hints are optional in the Messages API: accepted when well formed and ignored, since no prompt cache
     *  is offered to clients. They never change the text, the model or the limits. */
    private fun cacheHint(value: JsonElement) {
        val hint = Field.obj(value, "cache_control")
        Field.onlyKeys(hint, setOf("type", "ttl"))
        if (hint.get("type")?.takeIf { it.isJsonPrimitive }?.asString != "ephemeral")
            throw InvalidField("\"cache_control.type\" must be \"ephemeral\".")
        hint.get("ttl")?.let { if (Field.string(it, "cache_control.ttl") !in setOf("5m", "1h"))
            throw InvalidField("\"cache_control.ttl\" must be \"5m\" or \"1h\".") }
    }
    private fun message(role: String, content: String) = JsonObject().apply { addProperty("role", role); addProperty("content", content) }
}
