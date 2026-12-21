package nodellm.gateway

/**
 * The language of one utterance and, when detection was the only option, the way to learn from it. Callers submit [language] and,
 * once the speech job is done, report its transcription to [observe]. A choice from a request without a session never learns.
 */
class LanguageChoice internal constructor(val language: String?, private val pin: SessionLanguagePin?) {
    /** Reports the finished transcription of the utterance that used this choice; [audioMs] is the length of that audio. */
    fun observe(transcription: Transcription, audioMs: Long) { pin?.learn(transcription, audioMs) }
}

/**
 * Language stickiness of one speech session (a dictation conversation or a hands-free run), pure and host-checked.
 *
 * The rule: an explicit language (the request's, the master's setting, the phone locale the engine supports) always wins and is
 * never touched. Only when none exists the engine would detect per utterance, and short utterances are misdetected ("prova"
 * heard as "bravo", Greek or Portuguese for a few Italian words). So the first utterance with enough audio ([MINIMUM_DETECTION_MS])
 * is detected, and that language is pinned for the rest of the session. A later explicit language (the setting changed) clears the
 * pin, so the next fallback detects again; a new session starts with no pin. An explicit "auto" request detects that one utterance
 * and neither uses nor changes the pin.
 */
class SessionLanguagePin {
    private var pinned: String? = null

    /** The language pinned for this session, or null while none is. */
    @Synchronized fun pinnedLanguage(): String? = pinned

    /**
     * Decides the language of one utterance with the shared rule of [SpeechLanguage.forModel]. [preference] is the caller's setting
     * or phone locale, null for Automatic without a supported locale; it is read only when the request names no language.
     */
    @Synchronized fun choose(requested: String?, multilingual: Boolean, preference: () -> String?): LanguageChoice {
        if (!multilingual) return LanguageChoice(null, null)
        val tag = requested?.trim()?.lowercase()
        if (tag == SpeechLanguage.AUTO_REQUEST) return LanguageChoice(null, null)
        val explicit = SpeechLanguage.forModel(tag, true, preference)
        if (explicit != null) { pinned = null; return LanguageChoice(explicit, null) }
        return LanguageChoice(pinned, if (pinned == null) this else null)
    }

    /** Pins the detected language when [transcription] came from enough audio and real text; otherwise leaves detection open. */
    @Synchronized internal fun learn(transcription: Transcription, audioMs: Long) {
        if (pinned != null || audioMs < MINIMUM_DETECTION_MS || transcription.text.trim().length < MINIMUM_TEXT_CHARACTERS) return
        pinned = VoiceTurnNote.code(transcription.language)?.takeIf { it in WhisperLanguages.codes }
    }

    companion object {
        /**
         * Shortest audio whose detection is trusted: whisper decides the language from the first seconds of the window, and one or
         * two words (under about a second) are what produced the wrong languages; 2 s is roughly five to six spoken words.
         */
        const val MINIMUM_DETECTION_MS = 2_000L
        /** A transcript shorter than this on 2 s of audio is noise or a stock phrase, not a basis for the language. */
        const val MINIMUM_TEXT_CHARACTERS = 8
    }
}

/**
 * The pins of the live sessions, keyed by user and the session id a client sends (at most [MAXIMUM_ID_LENGTH] characters of
 * letters, digits, `-`, `_`, `.`). Bounded per user: a user's least recently used session beyond [capacity] is dropped, which only
 * means one more detection for that user, so one user opening many sessions never evicts another user's pins. The number of users
 * is bounded by the key registry. Without a valid id there is no session and the plain rule of [SpeechLanguage.forModel] applies.
 */
class SpeechLanguageSessions(private val capacity: Int = 16) {
    init { require(capacity >= 1) }
    private val pins = HashMap<String, LinkedHashMap<String, SessionLanguagePin>>()

    fun choose(userId: String, session: String?, requested: String?, multilingual: Boolean, preference: () -> String?): LanguageChoice {
        val pin = pinOf(userId, session) ?: return LanguageChoice(SpeechLanguage.forModel(requested, multilingual, preference), null)
        return pin.choose(requested, multilingual, preference)
    }

    @Synchronized private fun pinOf(userId: String, session: String?): SessionLanguagePin? {
        val id = id(session) ?: return null
        val own = pins.getOrPut(userId) {
            object : LinkedHashMap<String, SessionLanguagePin>(16, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SessionLanguagePin>) = size > capacity
            }
        }
        return own.getOrPut(id) { SessionLanguagePin() }
    }

    companion object {
        const val MAXIMUM_ID_LENGTH = 64
        /** The well-formed session id, or null. */
        fun id(session: String?): String? = session?.trim()?.takeIf { ID.matches(it) }
        private val ID = Regex("[A-Za-z0-9_.-]{1,$MAXIMUM_ID_LENGTH}")
    }
}
