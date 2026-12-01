package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/** Text subset of the Responses API. Nothing is stored, so `previous_response_id` is refused. */
object ResponsesRequest {
    private val fields = setOf("model", "input", "instructions", "max_output_tokens", "temperature", "top_p",
        "stream", "store", "metadata", "user", "text") + SamplingFields.extensions.keys

    fun parse(body: ByteArray): CompletionRequest {
        require(body.size <= 65_536)
        val data = JsonInput.objectFrom(body)
        Field.onlyKeys(data, fields)
        val model = Field.nonBlank(data.get("model"), "model")
        val stream = data.get("stream")?.let { Field.boolean(it, "stream") } ?: false
        data.get("store")?.let { Field.boolean(it, "store") }
        data.get("metadata")?.let { if (Field.obj(it, "metadata").size() > 16) throw InvalidField("\"metadata\" accepts at most 16 entries.") }
        data.get("user")?.let { Field.string(it, "user") }
        val grammar = data.get("text")?.let { text ->
            Field.onlyKeys(Field.obj(text, "text"), setOf("format"))
            StructuredOutput.fromResponses(text.asJsonObject.get("format"))
        } ?: ""
        val messages = JsonArray()
        data.get("instructions")?.let { messages.add(message("system", Field.string(it, "instructions"))) }
        val input = data.get("input") ?: throw InvalidField("\"input\" is required: a string or an array of messages.")
        if (input.isJsonPrimitive) messages.add(message("user", Field.string(input, "input")))
        else for (item in Field.array(input, "input")) {
            val value = item.takeIf { it.isJsonObject }?.asJsonObject ?: throw InvalidField("Each input item must be an object with \"role\" and \"content\".")
            // Stateless clients resend earlier output items as input: their `id` and `status` are echoes, ignored.
            if (value.keySet().any { it !in setOf("type", "role", "content", "id", "status") } ||
                (value.get("type")?.let { Field.string(it, "input[].type") } ?: "message") != "message")
                throw InvalidField("Input items must be messages with \"role\" and \"content\"; function calls, files and images are not supported.")
            value.get("id")?.let { if (Field.string(it, "input[].id").length > 256) throw InvalidField("\"input[].id\" accepts at most 256 characters.") }
            value.get("status")?.let { if (Field.string(it, "input[].status") != "completed") throw InvalidField("\"input[].status\" must be \"completed\" when echoed.") }
            val role = Field.string(value.get("role"), "input[].role")
            if (role !in setOf("user", "assistant", "system", "developer"))
                throw InvalidField("\"input[].role\" must be user, assistant, system or developer.")
            messages.add(message(role, content(value.get("content"))))
        }
        val parameters = JsonObject().apply {
            for ((source, target) in PARAMETERS) data.get(source)?.let { add(target, it) }
        }
        val internal = JsonObject().apply { addProperty("model", model); add("messages", messages); add("parameters", parameters) }
        val names = SamplingJson.publicNames(data, PARAMETERS)
        return CompletionRequest(GenerationRequest.parse(internal.toString().toByteArray(), names).withStructuredGrammar(grammar), stream)
    }

    private val PARAMETERS: Map<String, String> = mapOf("max_output_tokens" to "maximumTokens", "temperature" to "temperature", "top_p" to "topP") +
        SamplingFields.extensions

    /** A string, or `input_text`/`output_text` parts; images, files and tool items are refused. */
    private fun content(value: JsonElement?): String {
        if (value == null) throw InvalidField("\"input[].content\" is required.")
        if (value.isJsonPrimitive) return Field.string(value, "input[].content")
        val parts = Field.array(value, "input[].content")
        if (parts.size() !in 1..64) throw InvalidField("\"input[].content\" must have 1 to 64 parts.")
        return parts.joinToString("\n") { part ->
            val fields = part.takeIf { it.isJsonObject }?.asJsonObject ?: throw InvalidField("Content parts must be objects with \"type\" and \"text\".")
            if (fields.keySet().any { it !in setOf("type", "text", "annotations") } ||
                fields.get("type")?.takeIf { it.isJsonPrimitive }?.asString !in setOf("input_text", "output_text", "text"))
                throw InvalidField("Content parts must be input_text or output_text; images and files are not supported.")
            Field.string(fields.get("text"), "input[].content[].text")
        }
    }
    private fun message(role: String, content: String) = JsonObject().apply { addProperty("role", role); addProperty("content", content) }
}
