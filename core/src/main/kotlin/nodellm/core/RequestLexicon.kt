package nodellm.core

/**
 * Words that mark a turn as a request rather than small talk, in Italian and English: interrogatives, imperatives and
 * content verbs. A turn containing one of them is never SHORT, however brief. Matching is on whole lowercase words.
 */
object RequestLexicon {
    private val WORDS = setOf(
        // Italian
        "spiega", "spiegami", "spiegare", "cos", "cosa", "come", "perché", "perche", "quanto", "quanta", "quanti", "quante",
        "quale", "quali", "chi", "dove", "quando", "scrivi", "scrivimi", "calcola", "dimmi", "fai", "crea", "traduci",
        "riassumi", "elenca", "confronta", "mostra",
        // English
        "explain", "what", "how", "why", "which", "who", "where", "when", "write", "calculate", "tell", "make", "create",
        "translate", "summarize", "list", "compare", "show",
    )

    fun requests(text: String): Boolean = text.lowercase().split(Regex("[^\\p{L}]+")).any { it in WORDS }
}
