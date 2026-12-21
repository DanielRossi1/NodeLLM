package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonParser

/**
 * Voice lists from the page or the phone (parse, validate, cap, exclude network voices), the stored voice preference and its
 * fallback to automatic, and the profile validation of the two per-kind keys (docs/speech.md, "Voice choice").
 */
fun main() {
    fun array(json: String): JsonArray = JsonParser.parseString(json).asJsonArray

    val parsed = SpeechVoices.parse(array("""[
        {"id":"it-IT-local","name":"Italian local","lang":"it-IT","quality":400},
        {"id":"en-US-net","name":"English network","lang":"en-US","quality":500,"requiresNetwork":true},
        {"id":"it-IT-local","name":"Duplicate","lang":"it-IT"},
        {"id":"en-GB","name":"English","lang":"en-GB"},
        {"name":"no id","lang":"en"},
        {"id":"bad-lang","name":"bad","lang":"english words"},
        {"id":"ctrl\u0001","name":"control","lang":"en"},
        {"id":"no-lang-field"},
        "not an object",
        {"id":"huge-quality","name":"hq","lang":"de","quality":99999},
        {"id":"typed","name":5,"lang":"fr","quality":"x"}
    ]"""))
    check(parsed.map { it.id } == listOf("it-IT-local", "en-GB", "huge-quality", "typed")) { "malformed, duplicate and network entries are dropped: ${parsed.map { it.id }}" }
    check(parsed.first().quality == 400 && parsed.first().name == "Italian local") { "fields kept" }
    check(parsed.find { it.id == "huge-quality" }!!.quality == 1000) { "quality is capped" }
    check(parsed.find { it.id == "typed" }!!.name == "typed" && parsed.find { it.id == "typed" }!!.quality == 0) { "a non-string name falls back to the id; a non-numeric quality is 0" }
    check(SpeechVoices.parse(null).isEmpty() && SpeechVoices.parse(JsonArray()).isEmpty()) { "missing or empty list" }

    val many = JsonArray()
    repeat(SpeechVoices.MAXIMUM_VOICES + 50) { many.add(JsonParser.parseString("""{"id":"v$it","name":"v$it","lang":"en"}""")) }
    check(SpeechVoices.parse(many).size == SpeechVoices.MAXIMUM_VOICES) { "the list is capped at ${SpeechVoices.MAXIMUM_VOICES}" }

    val longId = "x".repeat(SpeechVoices.MAXIMUM_ID + 1)
    check(SpeechVoices.parse(array("""[{"id":"$longId","name":"long","lang":"en"}]""")).isEmpty()) { "an id over ${SpeechVoices.MAXIMUM_ID} characters is dropped" }
    check(SpeechVoices.isValidId("a".repeat(SpeechVoices.MAXIMUM_ID)) && !SpeechVoices.isValidId("")) { "id length bounds" }

    // Preference: automatic is the empty string; a saved voice resolves while listed and falls back once it disappears.
    check(SpeechVoices.isValidPreference(SpeechVoices.AUTOMATIC) && SpeechVoices.isValidPreference("it-IT-local")) { "valid preferences" }
    check(!SpeechVoices.isValidPreference("line\nbreak") && !SpeechVoices.isValidPreference("x".repeat(201))) { "invalid preferences" }
    val voices = parsed
    val auto = SpeechVoices.choose(voices, SpeechVoices.AUTOMATIC)
    check(auto.voice == null && !auto.fellBack) { "automatic uses the answer's language, no fallback notice" }
    val kept = SpeechVoices.choose(voices, "it-IT-local")
    check(kept.voice?.id == "it-IT-local" && !kept.fellBack) { "a listed voice is used" }
    val gone = SpeechVoices.choose(voices, "removed-voice")
    check(gone.voice == null && gone.fellBack) { "a voice that disappeared falls back to automatic and reports it" }
    val networkOnly = SpeechVoices.choose(SpeechVoices.parse(array("""[{"id":"en-US-net","name":"n","lang":"en-US","requiresNetwork":true}]""")), "en-US-net")
    check(networkOnly.fellBack) { "a network voice is never chosen" }

    // JSON round trip for the phone's reply: what is sent is what the page validates.
    val wire = SpeechVoices.toJson(voices)
    check(wire.size() == voices.size && wire[0].asJsonObject.get("requiresNetwork").asBoolean == false) { "the wire form is validated and marks no network" }
    check(SpeechVoices.parse(wire).map { it.id } == voices.map { it.id }) { "the wire form parses back to the same voices" }

    // Profile: the per-kind keys accept only automatic or a valid id, and stay per user (stored as strings).
    val profile = JsonParser.parseString("{}").asJsonObject
    val updated = PersonalProfile.update(profile, JsonParser.parseString("""{"speechVoiceApp":"it-IT-local","speechVoiceBrowser":""}""").asJsonObject)
    check(updated.get("speechVoiceApp").asString == "it-IT-local" && updated.get("speechVoiceBrowser").asString == "") { "preferences saved per kind" }
    for (bad in listOf("{\"speechVoiceApp\":\"two\\nlines\"}", "{\"speechVoiceBrowser\":\"${"x".repeat(201)}\"}", "{\"speechVoiceApp\":3}")) {
        check(runCatching { PersonalProfile.update(JsonParser.parseString("{}").asJsonObject, JsonParser.parseString(bad).asJsonObject) }.isFailure) { "refused: $bad" }
    }

    println("Speech voice checks passed: list parse/validate/cap, network voices excluded, preference fallback, wire round trip, profile keys")
}
