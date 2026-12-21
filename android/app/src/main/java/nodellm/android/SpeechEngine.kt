package nodellm.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.util.Locale
import nodellm.gateway.SpeechVoice
import nodellm.gateway.SpeechVoices

/**
 * The master's app voice (Profile > Personalization, "app" kind). The page sets it through SpeechPort ("prefer"); the native
 * hands-free speaker reads the same value. Empty means automatic: the voice of the answer's language.
 */
object SpeechVoiceChoice {
    @Volatile var preference: String = SpeechVoices.AUTOMATIC
}

/**
 * Text-to-speech on the phone (android.speech.tts). Used by the page through SpeechPort and by the native hands-free speaker.
 * Every method runs on the UI thread. Utterances are queued in order; cancel() stops them; release() frees the engine when the
 * activity is destroyed. A chosen voice that the device no longer holds falls back to the automatic language voice.
 */
class SpeechEngine(context: Context, private val finished: (Long) -> Unit = {}) {
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    /** True once the platform reported that no text-to-speech engine could start (none installed, or it failed to bind). */
    @Volatile var failed = false
        private set
    private val waiting = ArrayDeque<Pending>()

    private class Pending(val id: Long, val text: String, val locale: Locale)

    init {
        tts = TextToSpeech(context.applicationContext) { status -> main.post { initialized(status) } }
    }

    private fun initialized(status: Int) {
        val engine = tts ?: return
        if (status != TextToSpeech.SUCCESS) { tts = null; failed = true; waiting.clear(); return }
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) { utteranceId?.toLongOrNull()?.let { main.post { finished(it) } } }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { utteranceId?.toLongOrNull()?.let { main.post { finished(it) } } }
        })
        ready = true
        while (waiting.isNotEmpty()) { val next = waiting.removeFirst(); enqueue(next) }
    }

    /** Languages and voices of one tag, such as "it" or "en-US". available is false when the engine cannot speak it. */
    fun voices(locale: Locale): Result {
        val engine = tts?.takeIf { ready } ?: return Result(available = false, voices = emptyList(), ready = false)
        val support = engine.isLanguageAvailable(locale)
        val available = support == TextToSpeech.LANG_AVAILABLE || support == TextToSpeech.LANG_COUNTRY_AVAILABLE || support == TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE
        val names = installedVoices().filter { it.lang.substringBefore('-').equals(locale.language, ignoreCase = true) }.map(SpeechVoice::id).sorted()
        return Result(available = available, voices = names, ready = true)
    }

    /**
     * Every voice the device holds offline, as the page lists them. Network voices are left out; the list is validated and
     * capped by [SpeechVoices.parse]. Empty until the engine is ready.
     */
    fun installedVoices(): List<SpeechVoice> {
        val engine = tts?.takeIf { ready } ?: return emptyList()
        val array = JsonArray()
        runCatching { engine.voices.orEmpty() }.getOrDefault(emptySet())
            .filter { !it.isNetworkConnectionRequired }
            .forEach { voice ->
                array.add(JsonObject().apply {
                    addProperty("id", voice.name); addProperty("name", voice.name)
                    addProperty("lang", voice.locale.toLanguageTag()); addProperty("quality", voice.quality)
                })
            }
        return SpeechVoices.parse(array)
    }

    /** Queues one sentence. Accepted when the engine is ready or still starting; the sentence is spoken after start-up. */
    fun speak(id: Long, text: String, locale: Locale): Boolean {
        if (tts == null) return false
        val item = Pending(id, text, locale)
        if (!ready) { if (waiting.size >= MAXIMUM_WAITING) return false; waiting.addLast(item); return true }
        enqueue(item)
        return true
    }

    private fun enqueue(item: Pending) {
        val engine = tts ?: return
        val chosen = SpeechVoiceChoice.preference.takeIf { it.isNotEmpty() }?.let { name ->
            engine.voices.orEmpty().firstOrNull { it.name == name && !it.isNetworkConnectionRequired }
        }
        if (chosen != null) engine.voice = chosen else engine.language = item.locale
        engine.speak(item.text, TextToSpeech.QUEUE_ADD, null, item.id.toString())
    }

    fun cancel() {
        waiting.clear()
        tts?.stop()
    }

    fun release() {
        cancel()
        tts?.shutdown()
        tts = null
        ready = false
    }

    data class Result(val available: Boolean, val voices: List<String>, val ready: Boolean)

    private companion object { const val MAXIMUM_WAITING = 20 }
}
