package nodellm.gateway


/**
 * An answer with tools offered that ends by announcing an action ("I will search", "let me check", "cercherò", "controllo") and
 * makes no call. The model is asked once per user turn to call the tool now, or to give the final answer. Only the end of the answer
 * counts: a finished answer that mentions a plan in its middle is not re-prompted.
 */
internal object PlanAnnouncement {
    /** How much of the answer's end is read for an announcement. */
    const val TAIL_CHARACTERS = 200
    /** Output tokens a run must still have for one more step after the re-prompt. */
    const val MINIMUM_TOKENS = 128
    private const val PREFIX = "If a tool is needed, call "
    private const val SUFFIX = " If not, give the final answer."

    private val ENGLISH = Regex("(?i)(?<!\\p{L})(?:i will|i'll|i am going to|i'm going to|let me|let's|i need to)\\s+(?:now\\s+)?" +
        "(?:search|look|check|read|open|fetch|run|calculate|compute|verify|find|browse|test|query|inspect|review|examine|list)(?!\\p{L})")
    /** Italian announcements start a sentence, so a noun such as "il controllo" is not one. */
    private val ITALIAN = Regex("(?i)(?:^|[.!?:;]\\s+|\\n\\s*)(?:ora |adesso |quindi |ok,? |allora )?(?:ci |mi |lo |la |li )?" +
        "(?:cercher[oò]|controller[oò]|verificher[oò]|legger[oò]|aprir[oò]|calcoler[oò]|eseguir[oò]|prover[oò]|" +
        "cerco|controllo|verifico|leggo|apro|calcolo|eseguo|cerchiamo|controlliamo|verifichiamo|calcoliamo)(?!\\p{L})")
    private val SEARCH = Regex("(?i)search|cerc|look up|ricerc")
    private val FETCH = Regex("(?i)\\bfetch|\\bopen|\\bread the page|\\bapr|\\bleggo la pagina|\\bpagina")
    private val COMPUTE = Regex("(?i)calculat|comput|run|esegu|calcol")

    /** True when the last [TAIL_CHARACTERS] of [text] announce an action in English or Italian. */
    fun announces(text: String): Boolean {
        val tail = text.trimEnd().takeLast(TAIL_CHARACTERS)
        return ENGLISH.containsMatchIn(tail) || ITALIAN.containsMatchIn(tail)
    }

    /**
     * The re-prompt for this step, or null when none applies: tools must have been offered and allowed, the answer must end with an
     * announcement, the run must have room for one more step, and no re-prompt may have been used in this user turn.
     */
    fun reprompt(text: String, offered: List<String>, callsBlocked: Boolean, stopped: Boolean, used: Int, roomForStep: Boolean): String? {
        if (offered.isEmpty() || callsBlocked || !stopped || used > 0 || !roomForStep || !announces(text)) return null
        return PREFIX + target(text, offered) + " now." + SUFFIX
    }

    /** The tool the announcement points to, when one is offered and the words name its kind; otherwise every offered tool. */
    internal fun target(text: String, offered: List<String>): String {
        val tail = text.trimEnd().takeLast(TAIL_CHARACTERS)
        val pick = when {
            SEARCH.containsMatchIn(tail) && "web.search" in offered -> "web.search"
            FETCH.containsMatchIn(tail) && "web.fetch" in offered -> "web.fetch"
            COMPUTE.containsMatchIn(tail) && CodeRunTool.NAME in offered -> CodeRunTool.NAME
            else -> null
        }
        return pick ?: if (offered.size == 1) offered.single() else "one of these tools: ${offered.joinToString(", ")}"
    }

    /** True for the re-prompt text: the final gate must not read it as a request of the user. */
    fun isReprompt(text: String): Boolean = text.startsWith(PREFIX) && text.endsWith(SUFFIX)
}
