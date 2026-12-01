package nodellm.gateway

/** The rename a request asks for, as the source and target paths it names ("rinomina A in B", "da A a B", "rename A to B"). */
internal object RenameRequest {
    private val QUOTE = "[`'\"]?"
    private val PAIR = Regex("(?iu)(?<![\\p{L}\\p{N}_./-])$QUOTE(${ClaimLexicon.PATH.pattern})$QUOTE\\s+(?:in|a|to|as|into|->|→)\\s+" +
        "$QUOTE(${ClaimLexicon.PATH.pattern})")
    /** A request that repeats an earlier one: "rifai", "ripeti", "again", "redo", "stessa rinomina". */
    private val REDO = Regex("(?iu)(?<!\\p{L})(?:rifai|rifare|rifatto|ripeti|ripetere|riprova|riprovare|ancora|di nuovo|again|redo|retry|repeat|" +
        "stessa|stesso|same)(?!\\p{L})")

    /** The source and target a text names for a rename, or null when it names none. */
    fun pair(text: String): Pair<String, String>? = PAIR.find(text)?.let { match ->
        normalize(match.groupValues[1]) to normalize(match.groupValues[2])
    }

    /** The rename of [current]: its own pair, or for a redo without one the most recent of [earlier] (oldest first) that names one. */
    fun requested(current: String, earlier: List<String>): Pair<String, String>? {
        if (!ClaimLexicon.asks(WorkKind.RENAME, current)) return null
        pair(current)?.let { return it }
        if (!REDO.containsMatchIn(current)) return null
        return earlier.asReversed().firstNotNullOfOrNull { text -> pair(text)?.takeIf { ClaimLexicon.asks(WorkKind.RENAME, text) } }
    }

    private fun normalize(path: String): String = path.trim('`', '"', '\'').removePrefix("./")
}
