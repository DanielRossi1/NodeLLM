package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*

/**
 * Fake tokenizer: one id per UTF-8 byte, with a leading special id 1 when requested; id 1 renders as nothing.
 * [models] and [tokenizer] select the empty-queue and no-tokenizer variants.
 */
class TokenFixture(models: List<ModelCapabilities> = listOf(ModelCapabilities("fixture", true)), tokenizer: Boolean = true) : AutoCloseable {
    val master = Identity("test-master", "native", Role.MASTER, emptySet())
    val keys = KeyRegistry()
    val secret = keys.issue(master, Channel.NATIVE, "tokens", Scopes.user).secret
    val noScopeSecret = keys.issue(master, Channel.NATIVE, "bare", setOf("jobs:read")).secret
    private val backend = object : InferenceBackend {
        override val models = models
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit) = GenerationOutcome(FinishReason.STOP, 0, 0)
        override fun tokenize(model: String, text: String, addSpecial: Boolean): IntArray {
            if (!tokenizer) return super.tokenize(model, text, addSpecial)
            if (text == "BIG") return IntArray(32_769)
            val ids = text.toByteArray().map { it.toInt() and 0xff }
            return (if (addSpecial) listOf(1) + ids else ids).toIntArray()
        }
        override fun detokenize(model: String, tokens: IntArray): String =
            if (!tokenizer) super.detokenize(model, tokens) else {
                // The adapter reports ids outside the vocabulary the same way (see NativeBackend.detokenize).
                require(tokens.all { it in 0..255 }) { "Token id outside the vocabulary." }
                tokens.filter { it != 1 }.map { it.toChar() }.joinToString("") }
        override fun promptTokens(model: String, messages: List<ChatMessage>, parameters: GenerationParameters): IntArray =
            if (!tokenizer) super.promptTokens(model, messages, parameters) else IntArray(messages.sumOf { it.content.length })
        override fun close() = Unit
    }
    val engine = JobEngine(PriorityScheduler(QueuePolicy()), backend, keys::active)
    val gateway = Gateway(keys, engine, limiter = RequestRateLimiter.unlimited())

    fun send(method: String, path: String, body: String, auth: String = secret, contentType: String = "application/json"): Reply =
        gateway.dispatch(method, path, "Bearer $auth", contentType, body.toByteArray())
    fun post(path: String, body: String, contentType: String = "application/json") = send("POST", path, body, contentType = contentType)
    fun json(reply: Reply) = JsonParser.parseString(reply.body).asJsonObject
    override fun close() = engine.close()
}
