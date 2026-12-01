package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

data class CompletionRequest(val generation: GenerationRequest, val stream: Boolean,
                             val stops: List<String> = emptyList(), val includeUsage: Boolean = false) {
    companion object {
        fun parse(body: ByteArray): CompletionRequest {
            require(body.size <= 65_536)
            val data = JsonInput.objectFrom(body)
            Field.onlyKeys(data, setOf("model", "messages", "stream", "temperature", "top_p",
                "max_tokens", "max_completion_tokens", "n", "top_k", "min_p", "repeat_penalty", "repeat_last_n", "seed",
                "stop", "stream_options", "response_format") + SamplingFields.extensions.keys + NO_OP.keys)
            for ((key, accepted) in NO_OP) data.get(key)?.let { if (!accepted(it)) throw InvalidField(noOpMessage(key)) }
            val model = Field.nonBlank(data.get("model"), "model")
            if (data.has("max_tokens") && data.has("max_completion_tokens"))
                throw InvalidField("Send only one of \"max_tokens\" and \"max_completion_tokens\".")
            if (data.has("n") && Field.number(data.get("n"), "n") != 1.0)
                throw InvalidField("\"n\" must be 1: one completion is generated per request.")
            val stream = data.get("stream")?.let { Field.boolean(it, "stream") } ?: false
            val parameters = JsonObject()
            for ((source, target) in PARAMETERS) if (data.has(source)) parameters.add(target, data.get(source))
            val internal = JsonObject().apply {
                addProperty("model", model); add("messages", textParts(data.get("messages"))); add("parameters", parameters)
            }
            val stops = data.get("stop")?.takeUnless { it.isJsonNull }?.let(::stops) ?: emptyList()
            StopFilter.validate(stops)
            val options = data.get("stream_options")?.takeUnless { it.isJsonNull }
            val includeUsage = if (options == null) false else {
                if (!stream) throw InvalidField("\"stream_options\" is allowed only with \"stream\": true.")
                val fields = Field.obj(options, "stream_options")
                Field.onlyKeys(fields, setOf("include_usage"))
                fields.get("include_usage")?.let { Field.boolean(it, "stream_options.include_usage") } ?: false
            }
            val grammar = StructuredOutput.fromChat(data.get("response_format"))
            val names = SamplingJson.publicNames(data, PARAMETERS)
            val generation = GenerationRequest.parse(internal.toString().toByteArray(), names).withStructuredGrammar(grammar)
            return CompletionRequest(generation, stream, stops, includeUsage)
        }

        /** Public sampling field to internal parameter name. */
        private val PARAMETERS: Map<String, String> = mapOf("temperature" to "temperature", "top_p" to "topP",
            "max_tokens" to "maximumTokens", "max_completion_tokens" to "maximumTokens",
            "top_k" to "topK", "min_p" to "minP", "repeat_penalty" to "repeatPenalty", "repeat_last_n" to "repeatLastN", "seed" to "seed") +
            SamplingFields.extensions
        /** Fields clients send with their defaults: accepted only with the value that changes nothing, like `n: 1`. */
        private val NO_OP: Map<String, (JsonElement) -> Boolean> = mapOf(
            "user" to { it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString.length <= 256 },
            "logprobs" to { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && !it.asBoolean },
        )
        private fun noOpMessage(key: String) = if (key == "user") "\"user\" must be a string of at most 256 characters."
            else "\"$key\" is accepted only as false; log probabilities are not provided."
        private fun textType(value: JsonElement?) = value?.isJsonPrimitive == true && value.asJsonPrimitive.isString && value.asString == "text"
        /** Content given as text parts ([{type:"text",text}], valid in Chat Completions) becomes the same string; other parts stay invalid. */
        private fun textParts(messages: JsonElement?): JsonElement? {
            if (messages == null || !messages.isJsonArray) return messages
            return JsonArray().apply { messages.asJsonArray.forEach { item ->
                val content = item.takeIf { it.isJsonObject }?.asJsonObject?.get("content")
                if (content == null || !content.isJsonArray) { add(item); return@forEach }
                val parts = content.asJsonArray
                if (parts.size() !in 1..64 || !parts.all { part -> part.isJsonObject &&
                    part.asJsonObject.keySet() == setOf("type", "text") && textType(part.asJsonObject.get("type")) &&
                    part.asJsonObject.get("text").let { it.isJsonPrimitive && it.asJsonPrimitive.isString } })
                    throw InvalidField("Message content parts must be {\"type\": \"text\", \"text\": \"...\"}, 1 to 64 per message; images and files are not supported.")
                add(item.asJsonObject.deepCopy().apply { addProperty("content", parts.joinToString("\n") { it.asJsonObject.get("text").asString }) })
            } }
        }
        /** Chat Completions accepts one string or up to four; each must be a non-empty string. */
        fun stops(value: JsonElement): List<String> {
            val items = if (value.isJsonArray) value.asJsonArray.toList() else listOf(value)
            return items.map { Field.string(it, "stop").also { text -> if (text.isEmpty()) throw InvalidField("\"stop\" must not be empty.") } }.distinct()
        }
    }
}
