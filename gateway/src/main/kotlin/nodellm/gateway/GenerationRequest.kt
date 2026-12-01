package nodellm.gateway

import com.google.gson.JsonElement
import nodellm.core.GenerationParameters
import nodellm.core.ChatMessage

data class GenerationRequest(val messages: List<ChatMessage>, val model: String?, val parameters: GenerationParameters,
                             val suppliedParameters: Set<String> = nodellm.core.SamplingSettings.fields,
                             /** Attachment IDs per index of [messages]; resolved by [Attachments.expand] before submission. */
                             val attachments: Map<Int, List<String>> = emptyMap()) {
    companion object {
        /** [names] maps internal parameter names to the public names the endpoint's client used, for error messages. */
        fun parse(body: ByteArray, names: Map<String, String> = emptyMap()): GenerationRequest {
            require(body.size <= 65_536)
            val data = JsonInput.objectFrom(body)
            Field.onlyKeys(data, setOf("prompt", "messages", "parameters", "model"))
            if (data.has("prompt") == data.has("messages"))
                throw InvalidField("Send either \"messages\" (a list of chat turns) or \"prompt\" (one user text), not both or neither.")
            val turns = if (data.has("prompt")) emptyList() else Field.array(data.get("messages"), "messages").map { value ->
                value.takeIf { it.isJsonObject }?.asJsonObject ?: throw InvalidField("Each message must be an object with \"role\" and \"content\".")
            }
            val all = if (data.has("prompt")) listOf("user" to Field.nonBlank(data.get("prompt"), "prompt"))
                else turns.map { message ->
                    val keys = message.keySet()
                    if (keys != setOf("role", "content") && keys != setOf("role", "content", "attachments"))
                        throw InvalidField("Each message accepts only \"role\", \"content\" and optionally \"attachments\".")
                    Field.nonBlank(message.get("role"), "messages[].role") to Field.nonBlank(message.get("content"), "messages[].content")
                }
            val ids = turns.map { message -> message.get("attachments")?.let { list ->
                Field.array(list, "messages[].attachments").map { id -> attachmentId(id) } } ?: emptyList() }
            // Client system/developer messages are accepted only as a leading block. They become client
            // instructions placed below the master prompt and skills, and never grant permissions.
            val leading = all.takeWhile { it.first in instructionRoles }
            val conversation = all.drop(leading.size)
            if (conversation.any { it.first !in setOf("user", "assistant") })
                throw InvalidField("Message roles must be user or assistant; system and developer messages are accepted only before the first user or assistant message.")
            val messages = conversation.map { (role, content) -> ChatMessage(role, content) }
            val attached = ids.drop(leading.size).withIndex().filter { it.value.isNotEmpty() }.associate { it.index to it.value }
            if (ids.take(leading.size).any { it.isNotEmpty() }) throw InvalidField("Attachments can be added only to user messages after the instructions.")
            if (attached.keys.any { messages[it].role != "user" }) throw InvalidField("Attachments can be added only to user messages.")
            if (attached.values.sumOf { it.size } > 8) throw InvalidField("A request accepts at most 8 attachments in total.")
            if (attached.values.any { it.distinct().size != it.size }) throw InvalidField("An attachment id is repeated in the same message.")
            if (messages.isEmpty()) throw InvalidField("\"messages\" must contain at least one user message.")
            if (messages.size > nodellm.core.PromptMessageLimit.HISTORY)
                throw InvalidField("\"messages\" holds at most ${nodellm.core.PromptMessageLimit.HISTORY} turns; send the most recent ones.")
            if (messages.last().role != "user") throw InvalidField("The last message must have role \"user\".")
            if (all.sumOf { it.second.length } + 2 * maxOf(0, leading.size - 1) > 32_000)
                throw InvalidField("The text of all messages together must not exceed 32000 characters.")
            val parameterObject = data.get("parameters")?.let { Field.obj(it, "parameters") }
            val parameters = (if (parameterObject != null) SamplingJson.parse(parameterObject, effort = true, names)
                else GenerationParameters()).copy(clientInstructions = leading.joinToString("\n\n") { it.second })
            val model = data.get("model")?.let { Field.string(it, "model") }
            return GenerationRequest(messages, model, parameters, parameterObject?.keySet()?.toSet() ?: emptySet(), attached)
        }

        private fun attachmentId(value: JsonElement): String {
            val text = Field.nonBlank(value, "messages[].attachments")
            if (runCatching { java.util.UUID.fromString(text) }.isFailure)
                throw InvalidField("\"messages[].attachments\" must contain attachment ids (UUID strings).")
            return text
        }
        private val instructionRoles = setOf("system", "developer")
    }
}
