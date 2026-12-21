package nodellm.core

import com.google.gson.Gson
import com.google.gson.JsonParser
import java.util.UUID

/** The master's choice: an installed voice package, one of its voices and the speaking rate. */
data class TtsSelection(val id: String, val voice: Int, val speed: Float, val quality: String = TtsQuality.DEFAULT)

/**
 * Denoising steps per voice quality. Measured on the phone (docs/speech.md): real-time factor grows linearly with the steps (3: 0.26, 5: 0.36-0.40, 8: 0.55-0.64 with
 * three threads on the performance cores), so every level is faster than real time there. Standard is the engine's own default and the lowest level
 * this project treats as full quality; Fast trades some clarity for speed and has not been judged by a listener; High spends the headroom on steps.
 */
object TtsQuality {
    const val FAST = "fast"
    const val STANDARD = "standard"
    const val HIGH = "high"
    const val DEFAULT = STANDARD
    private val stepsOf = mapOf(FAST to 3, STANDARD to 5, HIGH to 8)
    val all: Set<String> get() = stepsOf.keys
    fun steps(quality: String): Int = stepsOf[quality] ?: stepsOf.getValue(DEFAULT)
}

/**
 * The master's one active voice model, stored as the record [NAME] (the [RecordStore] port) like [SpeechModelSelection].
 * Selecting loads nothing. A stored value that is unreadable or out of range yields no selection; reads never rewrite it.
 */
class TtsModelSelection(private val records: RecordStore) {
    private val gson = Gson()

    fun current(): TtsSelection? = runCatching {
        val bytes = records.read(NAME)?.takeIf { it.size <= MAX_BYTES } ?: return@runCatching null
        val json = JsonParser.parseString(String(bytes, Charsets.UTF_8)).asJsonObject
        val id = json.get("id")?.takeIf { it.isJsonPrimitive }?.asString?.also { UUID.fromString(it) } ?: return@runCatching null
        val voice = json.get("voice")?.asInt ?: DEFAULT_VOICE
        val speed = json.get("speed")?.asFloat ?: DEFAULT_SPEED
        val quality = json.get("quality")?.asString ?: TtsQuality.DEFAULT
        if (voice !in 0..MAX_VOICE || speed !in MIN_SPEED..MAX_SPEED || quality !in TtsQuality.all) null else TtsSelection(id, voice, speed, quality)
    }.getOrNull()

    /** Stores [selection], or clears it when null. Atomic: the previous value stays on failure. */
    fun select(selection: TtsSelection?) {
        if (selection == null) { if (records.exists(NAME)) check(records.delete(NAME)) { "Could not clear the voice model selection" }; return }
        require(runCatching { UUID.fromString(selection.id) }.isSuccess) { "Voice model id must be a UUID" }
        require(selection.voice in 0..MAX_VOICE) { "Voice must be between 0 and $MAX_VOICE" }
        require(selection.speed in MIN_SPEED..MAX_SPEED) { "Speed must be between $MIN_SPEED and $MAX_SPEED" }
        require(selection.quality in TtsQuality.all) { "Quality must be one of ${TtsQuality.all.joinToString()}" }
        check(records.create()) { "Could not create the model folder" }
        records.writeAtomic(NAME, gson.toJson(mapOf("id" to selection.id, "voice" to selection.voice, "speed" to selection.speed, "quality" to selection.quality)).toByteArray(Charsets.UTF_8),
            "Could not save the voice model selection")
    }

    companion object {
        const val NAME = "tts-model.json"
        const val DEFAULT_VOICE = 0
        const val DEFAULT_SPEED = 1.0f
        const val MIN_SPEED = 0.8f
        const val MAX_SPEED = 1.3f
        const val MAX_VOICE = 255
        private const val MAX_BYTES = 2048
    }
}
