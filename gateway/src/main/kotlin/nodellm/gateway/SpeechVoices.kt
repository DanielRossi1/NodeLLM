package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * One speech voice a device lists. [id] is what a preference stores: the TextToSpeech voice name on the phone, the
 * voiceURI in the browser. [name] and [lang] are for display and language matching, [quality] is the platform's rank.
 */
data class SpeechVoice(val id: String, val name: String, val lang: String, val quality: Int)

/**
 * Validation of voice lists sent by a device and of the per-user voice preference (docs/speech.md, "Voice choice").
 * Network voices are excluded: a read-aloud must work offline, so only voices the device holds are offered.
 */
object SpeechVoices {
    const val MAXIMUM_VOICES = 200
    const val MAXIMUM_ID = 200
    /** Stored preference meaning "Automatic (match the answer's language)". */
    const val AUTOMATIC = ""
    /** Profile keys holding the preference per platform kind. */
    const val APP_KEY = "speechVoiceApp"
    const val BROWSER_KEY = "speechVoiceBrowser"
    private val LANGUAGE = Regex("[a-z]{2,3}(-[A-Za-z0-9]{1,8})*")

    /** A voice id or name: 1 to 200 characters, no control characters. */
    fun isValidId(value: String): Boolean = value.length in 1..MAXIMUM_ID && value.none { it.isISOControl() }

    /** A stored preference: automatic (empty) or one valid voice id. */
    fun isValidPreference(value: String): Boolean = value == AUTOMATIC || isValidId(value)

    /**
     * Keeps well-formed voices in device order. Malformed entries, duplicate ids, voices without a valid language and voices
     * that need the network are dropped; the list is capped at [MAXIMUM_VOICES]. A missing array is an empty list.
     */
    fun parse(array: JsonArray?): List<SpeechVoice> {
        if (array == null) return emptyList()
        val seen = HashSet<String>()
        val result = ArrayList<SpeechVoice>()
        for (element in array) {
            if (result.size >= MAXIMUM_VOICES) break
            if (!element.isJsonObject) continue
            val voice = parseOne(element.asJsonObject) ?: continue
            if (seen.add(voice.id)) result += voice
        }
        return result
    }

    /** The wire form of a validated list: objects with id, name, lang, quality and requiresNetwork false. */
    fun toJson(voices: List<SpeechVoice>): JsonArray = JsonArray().also { array ->
        voices.forEach { voice ->
            array.add(JsonObject().apply {
                addProperty("id", voice.id); addProperty("name", voice.name); addProperty("lang", voice.lang)
                addProperty("quality", voice.quality); addProperty("requiresNetwork", false)
            })
        }
    }

    private fun parseOne(json: JsonObject): SpeechVoice? {
        val id = string(json, "id") ?: return null
        val name = string(json, "name") ?: id
        val lang = string(json, "lang") ?: return null
        if (!isValidId(id) || !isValidId(name) || !LANGUAGE.matches(lang)) return null
        if (bool(json, "requiresNetwork") == true) return null
        val quality = int(json, "quality")?.coerceIn(0, 1000) ?: 0
        return SpeechVoice(id, name, lang, quality)
    }

    private fun string(json: JsonObject, key: String): String? =
        json.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun bool(json: JsonObject, key: String): Boolean? =
        json.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

    private fun int(json: JsonObject, key: String): Int? =
        json.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asNumber?.toInt()

    /**
     * The voice a preference resolves to: the saved voice when the list still holds it, otherwise automatic (null voice)
     * with [fellBack] set, so the page can say once that the saved voice is gone.
     */
    data class Choice(val voice: SpeechVoice?, val fellBack: Boolean)

    fun choose(voices: List<SpeechVoice>, preference: String): Choice {
        if (preference == AUTOMATIC) return Choice(null, false)
        val voice = voices.firstOrNull { it.id == preference }
        return Choice(voice, fellBack = voice == null)
    }
}
