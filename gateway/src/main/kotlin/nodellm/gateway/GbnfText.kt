package nodellm.gateway

/** Text encodings for grammar literals: JSON text first, then the GBNF quoting around it. */
object GbnfText {
    /** The JSON string literal for [text], with the escapes RFC 8259 requires. */
    fun jsonString(text: String): String = buildString {
        append('"')
        for (char in text) when (char) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (char < ' ') append("\\u%04x".format(char.code)) else append(char)
        }
        append('"')
    }

    /** A GBNF double-quoted literal matching exactly [text]. */
    fun literal(text: String): String = buildString {
        append('"')
        for (char in text) when (char) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (char < ' ') append("\\x%02x".format(char.code)) else append(char)
        }
        append('"')
    }
}
