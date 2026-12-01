package nodellm.gateway

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import nodellm.core.*

/** Tokenizer and prompt-count endpoints. Every engine call waits in the global queue, so master priority applies. */
class TokenRoutes(private val engine: JobEngine, private val personalize: (Identity, GenerationRequest) -> GenerationRequest) {
    fun handle(identity: Identity, method: String, path: String, type: String?, body: ByteArray): Reply? {
        if (!TokenLimits.isTokenPath(path)) return null
        if (method != "POST") return Reply.error(405, "METHOD_NOT_ALLOWED", "Use POST for token endpoints.")
        if ("inference:submit" !in identity.scopes) return Reply.error(403, "SCOPE_REQUIRED", "Inference permission is missing.")
        if (type?.substringBefore(';') != "application/json") return Reply.error(415, "JSON_REQUIRED", "Content-Type application/json is required.")
        if (body.size > TokenLimits.BODY_BYTES) return Reply.error(413, "BODY_TOO_LARGE", "Request exceeds the 1 MiB limit.")
        return try {
            when (path) {
                "/v1/tokenize" -> tokenize(identity, body)
                "/v1/detokenize" -> detokenize(identity, body)
                "/v1/messages/count_tokens" -> count(identity, MessagesRequest.parse(body, counting = true).generation) {
                    Reply.json(200, mapOf("input_tokens" to it)) }
                else -> count(identity, GenerationRequest.parse(body)) { Reply.json(200, mapOf("count" to it)) }
            }
        } catch (error: QueueFull) {
            Reply.error(429, "QUEUE_FULL", error.message ?: "The queue is full. Try again later.")
        } catch (error: IllegalArgumentException) {
            Reply.error(400, "INVALID_REQUEST", "Invalid token request: ${error.message ?: "check the fields"}")
        } catch (error: UnsupportedOperationException) {
            Reply.error(501, "TOKENIZER_UNAVAILABLE", error.message ?: "Tokenization is unavailable on this runtime.")
        } catch (error: IllegalStateException) {
            Reply.error(503, "ENGINE_UNAVAILABLE", error.message ?: "Engine unavailable.")
        } catch (_: RuntimeException) {
            Reply.error(400, "INVALID_REQUEST", "Invalid JSON or fields for a token request.")
        }
    }

    private fun tokenize(identity: Identity, body: ByteArray): Reply {
        val data = JsonInput.objectFrom(body, TokenLimits.BODY_BYTES)
        require(data.keySet().all { it in setOf("model", "content", "messages", "add_special") })
        require(data.has("content") xor data.has("messages")) { "send exactly one of content or messages" }
        val model = resolve(data.optionalString("model"))
        if (data.has("messages")) {
            require(!data.has("add_special")) { "add_special applies to content only; the template decides for messages" }
            val generation = personalize(identity, GenerationRequest.parse(JsonObject().apply {
                addProperty("model", model); add("messages", data.get("messages")) }.toString().toByteArray()))
            val tokens = engine.control(identity, Endpoints.TOKENS, TokenLimits.TIMEOUT_MILLIS) {
                it.promptTokens(model, generation.messages, generation.parameters) }
            return tokenReply(tokens)
        }
        val text = data.get("content").also { require(it.isJsonPrimitive && it.asJsonPrimitive.isString) { "content must be a string" } }.asString
        if (text.toByteArray(Charsets.UTF_8).size > TokenLimits.CONTENT_BYTES)
            return Reply.error(413, "CONTENT_TOO_LARGE", "Content exceeds 256 KiB.")
        val addSpecial = data.get("add_special")?.let { require(it.isJsonPrimitive && it.asJsonPrimitive.isBoolean) { "add_special must be a boolean" }; it.asBoolean } ?: true
        return tokenReply(engine.control(identity, Endpoints.TOKENS, TokenLimits.TIMEOUT_MILLIS) { it.tokenize(model, text, addSpecial) })
    }

    private fun tokenReply(tokens: IntArray): Reply {
        if (tokens.size > TokenLimits.TOKENS) return Reply.error(413, "TOO_MANY_TOKENS", "The result exceeds 32768 tokens.")
        return Reply.json(200, mapOf("tokens" to tokens.toList(), "count" to tokens.size))
    }

    private fun detokenize(identity: Identity, body: ByteArray): Reply {
        val data = JsonInput.objectFrom(body, TokenLimits.BODY_BYTES)
        require(data.keySet().all { it in setOf("model", "tokens") })
        val model = resolve(data.optionalString("model"))
        val array = data.get("tokens")?.takeIf { it.isJsonArray }?.asJsonArray ?: throw IllegalArgumentException("tokens must be an array")
        require(array.size() <= TokenLimits.TOKENS) { "at most 32768 tokens" }
        val ids = IntArray(array.size()) { index -> tokenId(array[index]) }
        val text = engine.control(identity, Endpoints.TOKENS, TokenLimits.TIMEOUT_MILLIS) { it.detokenize(model, ids) }
        return Reply.json(200, mapOf("content" to text))
    }

    private fun count(identity: Identity, request: GenerationRequest, reply: (Int) -> Reply): Reply {
        val model = resolve(request.model)
        val generation = personalize(identity, request)
        val count = engine.control(identity, Endpoints.TOKENS, TokenLimits.TIMEOUT_MILLIS) {
            it.promptTokens(model, generation.messages, generation.parameters).size }
        return reply(count)
    }

    /** The model a request names, or the loaded one when no name is given. */
    private fun resolve(requested: String?): String {
        val models = engine.models
        check(models.isNotEmpty()) { "No model loaded." }
        return models.firstOrNull { requested == null || it.id == requested }?.id ?: throw IllegalArgumentException("Model unavailable.")
    }

    private fun tokenId(value: JsonElement): Int {
        require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber && INTEGER.matches(value.asJsonPrimitive.toString())) { "token ids must be non-negative integers" }
        return value.asLong.also { require(it <= Int.MAX_VALUE) { "token id too large" } }.toInt()
    }

    private fun JsonObject.optionalString(name: String): String? = get(name)?.let {
        require(it.isJsonPrimitive && it.asJsonPrimitive.isString) { "$name must be a string" }; it.asString }

    private companion object { val INTEGER = Regex("0|[1-9][0-9]{0,9}") }
}
