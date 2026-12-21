package nodellm.gateway

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject

/** Why dictation did not produce text; [wire] is the code sent to the page. */
enum class DictationCode(val wire: String) {
    PERMISSION_DENIED("PERMISSION_DENIED"),
    MIC_MUTED("MIC_MUTED"),
    /** Hands-free or another dictation holds the microphone. */
    MIC_BUSY("MIC_BUSY"),
    /** The capture could not open or stopped (no audio on any route, read error); the message is the phone's own. */
    MIC_FAILED("MIC_FAILED"),
    NO_SPEECH("NO_SPEECH"),
    /** No speech model is selected or its file is gone. */
    NO_MODEL("NO_MODEL"),
    /** The node has just started and is still reading the model library; try again shortly. */
    STARTING("STARTING"),
    /** The speech engine itself cannot run (native library, CPU); the message carries the node's reason. */
    STT_UNAVAILABLE("STT_UNAVAILABLE"),
    /** The node's speech queue refused the job. */
    QUEUE_REFUSED("QUEUE_REFUSED"),
    /** The queued transcription did not finish in time. */
    TIMEOUT("TIMEOUT"),
    /** The engine ran and failed; the message is the engine's own. */
    TRANSCRIPTION_FAILED("TRANSCRIPTION_FAILED"),
    NOT_VISIBLE("NOT_VISIBLE"),
}

/** A command from the page to the app for dictation (docs/speech.md, "Dictation"). */
sealed interface DictationCommand {
    /**
     * [language] is an optional BCP-47 tag for the transcription; absent means the master's preference. [session] is the optional id
     * of the dictation conversation, so the language detected on its first long utterance stays fixed ([SessionLanguagePin]).
     */
    data class Start(val language: String?, val session: String? = null) : DictationCommand
    data object Stop : DictationCommand
    data object Cancel : DictationCommand
    data object Query : DictationCommand
}

/**
 * The dictation messages of the voice port. They share the port with hands-free, so [parse] accepts only `dictation.*` types and
 * throws [IllegalArgumentException] for anything else; the caller then tries the hands-free protocol. JSON text only, size capped.
 *
 * page to app: `{"type":"dictation.query"}`, `{"type":"dictation.start","language"?:"it","session"?:"id"}`, `{"type":"dictation.stop"}`, `{"type":"dictation.cancel"}`
 * app to page: `{"type":"dictation.capability","available":true|false,"reason"?:code,"code"?:"NO_MODEL"|"ENGINE_UNAVAILABLE"|"STARTING","detail"?:text,"maxMs":60000}`, `{"type":"dictation.level","dbfs":-42.5}`,
 * `{"type":"dictation.transcript","text":"..."}`, `{"type":"dictation.error","code":code,"message":"..."}`
 */
object DictationProtocol {
    const val MAXIMUM_MESSAGE_BYTES = 4_096
    private const val PREFIX = "dictation."
    private val gson = GsonBuilder().serializeNulls().create()

    fun parse(text: String?): DictationCommand {
        val raw = text.orEmpty()
        require(raw.toByteArray(Charsets.UTF_8).size <= MAXIMUM_MESSAGE_BYTES) { "message too large" }
        val message = try { JsonInput.objectFrom(raw.toByteArray(Charsets.UTF_8), MAXIMUM_MESSAGE_BYTES) } catch (_: RuntimeException) { throw IllegalArgumentException("invalid JSON") }
        val type = message.get("type")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        require(type != null && type.startsWith(PREFIX)) { "not a dictation message" }
        return when (type) {
            "dictation.start" -> DictationCommand.Start(language(message), session(message))
            "dictation.stop" -> DictationCommand.Stop
            "dictation.cancel" -> DictationCommand.Cancel
            "dictation.query" -> DictationCommand.Query
            else -> throw IllegalArgumentException("unknown dictation type")
        }
    }

    /** [maxMs] is the longest recording the node accepts; the page stops at min(its own cap, maxMs). */
    fun capabilityMessage(available: Boolean, reason: DictationCode?, maxMs: Long, detail: String? = null, code: String? = null): String {
        require(maxMs > 0) { "the recording cap must be positive" }
        val body = JsonObject()
        body.addProperty("type", "dictation.capability")
        body.addProperty("available", available)
        if (reason != null) body.addProperty("reason", reason.wire)
        body.addProperty("maxMs", maxMs)
        if (!code.isNullOrBlank()) body.addProperty("code", code) // NO_MODEL or ENGINE_UNAVAILABLE, same as /api/capabilities speechToText.code
        if (!detail.isNullOrBlank()) body.addProperty("detail", detail) // the node's own reason, so the page can tell "no model" from "engine failed"
        return gson.toJson(body)
    }

    fun levelMessage(dbfs: Double): String {
        require(dbfs.isFinite()) { "level must be finite" }
        val body = JsonObject()
        body.addProperty("type", "dictation.level")
        body.addProperty("dbfs", dbfs)
        return gson.toJson(body)
    }

    fun transcriptMessage(text: String): String {
        val body = JsonObject()
        body.addProperty("type", "dictation.transcript")
        body.addProperty("text", text)
        return gson.toJson(body)
    }

    fun errorMessage(code: DictationCode, message: String): String {
        val body = JsonObject()
        body.addProperty("type", "dictation.error")
        body.addProperty("code", code.wire)
        body.addProperty("message", message)
        return gson.toJson(body)
    }

    private fun session(message: JsonObject): String? {
        if (!message.has("session") || message.get("session").isJsonNull) return null
        val element = message.get("session")
        require(element.isJsonPrimitive && element.asJsonPrimitive.isString) { "session must be a string" }
        return SpeechLanguageSessions.id(element.asString) ?: throw IllegalArgumentException("invalid session")
    }

    private fun language(message: JsonObject): String? {
        if (!message.has("language") || message.get("language").isJsonNull) return null
        val element = message.get("language")
        require(element.isJsonPrimitive && element.asJsonPrimitive.isString) { "language must be a string" }
        val tag = element.asString
        require(tag.length <= 16 && HandsFreeProtocol.LANGUAGE.matches(tag)) { "invalid language" }
        require(SpeechLanguage.accepts(tag)) { SpeechLanguage.UNSUPPORTED }
        return tag
    }
}
