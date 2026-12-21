package nodellm.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.Locale
import nodellm.gateway.Speaker
import nodellm.gateway.SpokenText

/**
 * Hands-free voice: reads a finished answer sentence by sentence with the platform TextToSpeech engine ([SpeechEngine]).
 * Never blocks the caller; everything runs on the UI thread. Nothing is spoken in another language's voice: when the engine has
 * no voice for the language, [done] gets a reason instead.
 */
internal class AndroidSpeaker(context: Context) : Speaker {
    private val main = Handler(Looper.getMainLooper())
    private var next = 0L
    private var lastId = -1L
    private var done: ((String?) -> Unit)? = null
    private val engine = SpeechEngine(context) { id -> if (id == lastId) finish(null) }

    override fun speak(text: String, language: String?, done: (String?) -> Unit): Boolean {
        if (engine.failed) return false
        main.post { begin(text, language, done) }
        return true
    }

    override val unavailableReason: String? get() = if (engine.failed) Speaker.NO_VOICE else null

    override fun stop() { main.post { this.done = null; lastId = -1; engine.cancel() } }

    /** Releases the engine; the activity is being destroyed. */
    fun release() { main.post { done = null; lastId = -1; engine.release() } }

    private fun begin(text: String, language: String?, finished: (String?) -> Unit) {
        done = finished
        val sentences = SpokenText.sentences(text)
        if (sentences.isEmpty()) { finish(null); return }
        val locale = language?.let(Locale::forLanguageTag) ?: Locale.getDefault()
        val voices = engine.voices(locale)
        if (voices.ready && !voices.available) { finish("No voice is installed for ${locale.displayLanguage}; the answer was not read aloud."); return }
        val first = next
        next += sentences.size
        lastId = next - 1
        sentences.forEachIndexed { index, sentence ->
            // A refusal in the middle of the list: the sentences already queued must not keep speaking after the report.
            if (!engine.speak(first + index, sentence, locale)) { abandon(if (engine.failed) Speaker.NO_VOICE else "Speech output is unavailable on this phone."); return }
        }
    }

    /** Stops what is already queued for this answer, then reports [problem]; the engine's completion for it is no longer awaited. */
    private fun abandon(problem: String) {
        lastId = -1
        engine.cancel()
        finish(problem)
    }

    private fun finish(problem: String?) {
        val callback = done ?: return
        done = null; lastId = -1
        callback(problem)
    }
}
