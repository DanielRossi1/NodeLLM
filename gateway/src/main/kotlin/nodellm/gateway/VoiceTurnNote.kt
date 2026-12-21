package nodellm.gateway

/**
 * The per-turn note of a spoken request: the language the user spoke (from the speech job) and the plain spoken style, because the
 * answer is read aloud. It is a turn note, not part of the system message, so the stable prefix stays byte-identical and short
 * turns (which get no tail) still carry the language. A typed turn never gets it.
 */
object VoiceTurnNote {
    private val names = mapOf("it" to "Italian", "en" to "English", "fr" to "French", "de" to "German", "es" to "Spanish", "pt" to "Portuguese")
    private val tag = Regex("[a-z]{2,3}")
    private const val STYLE = "Your answer will be read aloud: plain spoken sentences, no markdown, no emoji, no lists or code blocks."

    /** The primary language code of [raw] ("it", "it-IT", "Italian" detection output), or null when it is not a plain code. */
    fun code(raw: String?): String? = raw?.trim()?.lowercase()?.substringBefore('-')?.substringBefore('_')?.takeIf { tag.matches(it) }

    fun text(language: String?): String {
        val code = code(language)
        val hint = code?.let { "The user spoke ${names[it] ?: "the language with code $it"}; answer in ${names[it] ?: "that language"}." }
            ?: "Answer in the language the user spoke."
        return "$hint $STYLE"
    }
}
