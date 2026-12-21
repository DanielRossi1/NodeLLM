package nodellm.android

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebView
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.Locale
import nodellm.gateway.PageSpeech
import nodellm.gateway.SpeechVoices

/**
 * Speech channel for the local page, built like the master channel: a WebMessagePort is posted only to the
 * https://nodellm.local origin after each load. No JavascriptInterface is added, so other frames and origins never
 * receive a speech object. Messages are small JSON objects: speak {id,text,lang} (spoken by the app voice, as in hands-free; replies ok and, when refused, problem; later {kind:done,id,problem?}), voices {id,lang}, voiceList {id}, prefer {id,voice}, cancel.
 */
class SpeechPort(context: Context, node: NodeRuntime) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var port: WebMessagePort? = null
    /** Only the voice list, voice check and preference use the platform engine; speaking goes through the same voice as hands-free (one shared speaker; the hands-free answer takes precedence). */
    private val engine = SpeechEngine(context) { }
    private val appSpeaker = AppSpeaker.acquire(context, node)
    private val speech = PageSpeech(appSpeaker.page, COALESCE_MILLIS) { id, problem ->
        send(JsonObject().apply { addProperty("kind", "done"); addProperty("id", id); problem?.let { addProperty("problem", it) } })
    }

    /** UI thread, after every load of the local origin: replaces the port of the previous page and stops its speech. */
    fun attach(web: WebView) {
        port?.close()
        speech.cancel()
        val (local, remote) = web.createWebMessageChannel()
        local.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(source: WebMessagePort, message: WebMessage) { receive(message.data) }
        }, main)
        port = local
        web.postWebMessage(WebMessage(HANDSHAKE, arrayOf(remote)), Uri.parse(ORIGIN))
    }

    /** UI thread, activity destroyed: stops speech and releases the TextToSpeech engine. */
    fun release() {
        port?.close()
        port = null
        speech.cancel()
        appSpeaker.release()
        engine.release()
    }

    private fun receive(data: String?) {
        val text = data.orEmpty()
        if (text.toByteArray(Charsets.UTF_8).size > MAXIMUM_MESSAGE_BYTES) return
        val message = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return
        val id = runCatching { message.get("id").asLong }.getOrNull() ?: 0L
        when (runCatching { message.get("kind").asString }.getOrNull()) {
            "speak" -> reply(id, speakReply(id, message))
            "voices" -> reply(id, engine.voicesReply(message))
            "voiceList" -> reply(id, voiceListReply())
            "prefer" -> reply(id, preferReply(message))
            "cancel" -> speech.cancel()
        }
    }

    private fun reply(id: Long, body: JsonObject) {
        body.addProperty("id", id)
        body.addProperty("kind", "reply")
        send(body)
    }

    private fun send(body: JsonObject) {
        port?.postMessage(WebMessage(body.toString()))
    }

    /** Queues the text on the app voice (platform engine only without one); a refusal carries the reason for the page to show. */
    private fun speakReply(id: Long, message: JsonObject): JsonObject {
        val reply = JsonObject()
        val text = runCatching { message.get("text").asString }.getOrNull()
        val locale = locale(message)
        val valid = text != null && text.isNotBlank() && text.length <= MAXIMUM_TEXT && '\u0000' !in text && locale != null
        if (!valid) { reply.addProperty("ok", false); return reply }
        val accepted = speech.speak(id, text!!, locale!!.toLanguageTag())
        reply.addProperty("ok", accepted.ok)
        accepted.problem?.let { reply.addProperty("problem", it) }
        return reply
    }

    private fun SpeechEngine.voicesReply(message: JsonObject): JsonObject {
        val reply = JsonObject()
        val locale = locale(message)
        val result = when {
            locale == null -> SpeechEngine.Result(available = false, voices = emptyList(), ready = false)
            appSpeaker.appVoiceReady() -> SpeechEngine.Result(available = true, voices = emptyList(), ready = true)
            else -> voices(locale)
        }
        reply.addProperty("ok", true)
        reply.addProperty("ready", result.ready)
        reply.addProperty("available", result.available)
        if (!result.available) appSpeaker.page.unavailableReason?.let { reply.addProperty("problem", it) }
        reply.add("voices", JsonArray().also { array -> result.voices.forEach { array.add(it) } })
        return reply
    }

    /** Every offline voice the device holds, validated and capped; network voices are never listed. */
    private fun voiceListReply(): JsonObject = JsonObject().apply {
        addProperty("ok", true)
        add("voices", SpeechVoices.toJson(engine.installedVoices()))
    }

    /** Saves the app voice for hands-free and read-aloud; an invalid id is refused and the previous choice stays. */
    private fun preferReply(message: JsonObject): JsonObject {
        val value = runCatching { message.get("voice").asString }.getOrNull()
        val accepted = value != null && SpeechVoices.isValidPreference(value)
        if (value != null && accepted) SpeechVoiceChoice.preference = value
        return JsonObject().apply { addProperty("ok", accepted) }
    }

    private fun locale(message: JsonObject): Locale? {
        val tag = runCatching { message.get("lang").asString }.getOrNull()
        if (tag == null) return Locale.getDefault()
        return if (LANGUAGE.matches(tag)) Locale.forLanguageTag(tag) else null
    }

    private companion object {
        const val ORIGIN = "https://nodellm.local"
        const val HANDSHAKE = "nodellm:speech-port"
        const val MAXIMUM_TEXT = 1000
        const val MAXIMUM_MESSAGE_BYTES = 4096
        /** The page sends the sentences of one reply in a burst; waiting this long lets them reach the voice as one text (PageSpeech). */
        const val COALESCE_MILLIS = 60L
        val LANGUAGE = Regex("[a-z]{2,3}(-[A-Za-z0-9]{1,8})*")
    }
}
