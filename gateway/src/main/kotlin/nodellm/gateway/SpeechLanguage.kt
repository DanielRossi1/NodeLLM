package nodellm.gateway

import com.google.gson.JsonObject

/**
 * The speech language a user prefers (Profile > Personalization). [AUTOMATIC] stores nothing to send: the engine detects the
 * language. The codes are whisper's own and the set is closed, so a profile only holds a value the engine accepts.
 */
object SpeechLanguage {
    const val PROFILE_KEY = "speechLanguage"
    const val AUTOMATIC = ""
    val codes: Set<String> = setOf(AUTOMATIC, "it", "en", "fr", "de", "es", "pt")

    /**
     * The language a request should use when it does not name one, or null for detection. A chosen language wins; with Automatic
     * (the profile default) it is [phoneDefault], the phone's own language when the engine supports it, so a short utterance is not
     * left to per-clip detection (which turns a few Italian words into Greek or Portuguese). No phone default means detection.
     */
    fun preferred(profile: JsonObject, phoneDefault: String? = null): String? =
        PersonalProfile.stored(profile, PROFILE_KEY)?.takeIf { it in codes && it != AUTOMATIC } ?: supported(phoneDefault)

    /** The engine code for a locale tag such as "it_IT" or "it-IT", or null when the engine has no such language in [codes]. */
    fun supported(tag: String?): String? = tag?.trim()?.lowercase()?.split('-', '_')?.firstOrNull()?.takeIf { it in codes && it != AUTOMATIC }

    /** The explicit request meaning "detect the language"; the wire-level word, never a whisper code. */
    const val AUTO_REQUEST = "auto"

    /** What a refused language tells the caller; names the closed set so the fix is obvious. */
    val UNSUPPORTED: String get() = "language must be \"$AUTO_REQUEST\" or a language the speech engine supports, such as ${(codes - AUTOMATIC).sorted().joinToString(", ")}."

    /**
     * True when [tag] can be sent to the engine: omitted or blank (the profile applies), [AUTO_REQUEST], or an engine language after
     * the primary subtag rule of [forModel] ("it-IT" is "it"), in [WhisperLanguages] (every language the engine decodes; [codes] is only the UI set). Every entry that takes a language checks this before anything is
     * queued, so an unknown code is refused with a clear message instead of failing inside the engine.
     */
    fun accepts(tag: String?): Boolean {
        val value = tag?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return true
        return value == AUTO_REQUEST || primary(value) in WhisperLanguages.codes
    }

    /**
     * The language one speech job asks the engine for, shared by the HTTP transcription route, microphone_transcribe and
     * dictation. An explicit [requested] tag is reduced to its primary subtag ("it-IT" becomes "it", whisper takes the primary
     * code only); [AUTO_REQUEST] is an explicit request for detection (null, the profile is not read); a null or blank request
     * counts as omitted and uses the caller's [profilePreference] (read only when needed), null meaning automatic detection.
     * An English-only model ([multilingual] false) always decodes English, so it never receives a language. Callers validate
     * the tag's wire format before calling: this function does not reject codes.
     */
    fun forModel(requested: String?, multilingual: Boolean, profilePreference: () -> String?): String? {
        if (!multilingual) return null
        val tag = requested?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        return when (tag) {
            null -> profilePreference()
            AUTO_REQUEST -> null
            else -> primary(tag)
        }
    }

    private fun primary(tag: String): String = tag.substringBefore('-')
}
