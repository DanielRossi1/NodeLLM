package nodellm.gateway

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** A command from the page to the app on the hands-free port. */
sealed interface HandsFreeCommand {
    /** [language] is an optional language tag for STT and the fallback voice; [request] is the conversation-run options as JSON text. */
    data class Start(val language: String?, val request: String) : HandsFreeCommand
    data class UpdateRequest(val request: String) : HandsFreeCommand
    /** The run waits for the person on screen: utterances are dropped until [Resume]. */
    data class Wait(val reason: HandsFreeWaitReason) : HandsFreeCommand
    data object Resume : HandsFreeCommand
    data object Stop : HandsFreeCommand
}

/**
 * The message protocol of the hands-free port (docs/speech.md). JSON text only, no audio. Incoming messages are size capped and
 * validated; anything else is rejected with [IllegalArgumentException] so the port can ignore it.
 *
 * page to app: `{"type":"handsfree.start","language"?:"it","request":{...}}`, `{"type":"handsfree.request","request":{...}}`, `{"type":"handsfree.stop"}`,
 * `{"type":"handsfree.wait","reason":"approval"|"question"}`, `{"type":"handsfree.resume"}`
 * app to page: `{"type":"handsfree.state","state":"listening",...}`, `{"type":"voice.event","event":"transcript","data":{...}}` and,
 * at most 10 times a second while a session runs, `{"type":"handsfree.level","dbfs":-42.5}`
 */
object HandsFreeProtocol {
    const val HANDSHAKE = "nodellm:voice-port"
    const val MAXIMUM_MESSAGE_BYTES = 40_960
    const val MAXIMUM_REQUEST_BYTES = 32_768
    internal val LANGUAGE = Regex("[a-z]{2,3}(-[A-Za-z0-9]{1,8})*")
    private val gson = GsonBuilder().serializeNulls().create()

    fun parse(text: String?): HandsFreeCommand {
        val raw = text.orEmpty()
        require(raw.toByteArray(Charsets.UTF_8).size <= MAXIMUM_MESSAGE_BYTES) { "message too large" }
        val message = try { JsonInput.objectFrom(raw.toByteArray(Charsets.UTF_8), MAXIMUM_MESSAGE_BYTES) } catch (error: RuntimeException) { throw IllegalArgumentException("invalid JSON") }
        return when (message.string("type")) {
            "handsfree.start" -> HandsFreeCommand.Start(language(message), request(message))
            "handsfree.request" -> HandsFreeCommand.UpdateRequest(request(message))
            "handsfree.wait" -> HandsFreeCommand.Wait(waitReason(message))
            "handsfree.resume" -> HandsFreeCommand.Resume
            "handsfree.stop" -> HandsFreeCommand.Stop
            else -> throw IllegalArgumentException("unknown type")
        }
    }

    private fun JsonObject.string(name: String): String? = get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun waitReason(message: JsonObject): HandsFreeWaitReason {
        val wire = message.string("reason")
        return HandsFreeWaitReason.entries.firstOrNull { it.wire == wire } ?: throw IllegalArgumentException("invalid reason")
    }

    private fun language(message: JsonObject): String? {
        if (!message.has("language") || message.get("language").isJsonNull) return null
        val tag = message.string("language") ?: throw IllegalArgumentException("language must be a string")
        require(LANGUAGE.matches(tag) && tag.length <= 16) { "invalid language" }
        require(SpeechLanguage.accepts(tag)) { SpeechLanguage.UNSUPPORTED }
        return tag
    }

    private fun request(message: JsonObject): String {
        val element = message.get("request")
        require(element != null && element.isJsonObject) { "request must be an object" }
        val options = element.asJsonObject
        require(!options.has("messages")) { "request must not contain messages" }
        val text = gson.toJson(options)
        require(text.toByteArray(Charsets.UTF_8).size <= MAXIMUM_REQUEST_BYTES) { "request too large" }
        return text
    }

    fun stateMessage(state: HandsFreeState, message: String?, extras: Map<String, Any?>): String {
        val body = JsonObject()
        body.addProperty("type", "handsfree.state")
        body.addProperty("state", state.wire)
        if (message != null) body.addProperty("message", message)
        extras.forEach { (name, value) -> if (name != "type" && name != "state" && name != "message") body.add(name, gson.toJsonTree(value)) }
        return gson.toJson(body)
    }

    fun levelMessage(dbfs: Double): String {
        require(dbfs.isFinite()) { "level must be finite" }
        val body = JsonObject()
        body.addProperty("type", "handsfree.level")
        body.addProperty("dbfs", dbfs)
        return gson.toJson(body)
    }

    fun eventMessage(name: String, data: Map<String, Any?>): String {
        val body = JsonObject()
        body.addProperty("type", "voice.event")
        body.addProperty("event", name)
        // The same serializer as the SSE `data:` line, so the page parses identical JSON on both paths.
        body.add("data", JsonParser.parseString(Reply.json(200, data).body))
        return gson.toJson(body)
    }
}
