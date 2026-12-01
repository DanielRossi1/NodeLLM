package nodellm.gateway

/** Code is content: fenced blocks and inline code spans keep their text verbatim, so markers inside them are never protocol. */
internal object CodeSpans {
    private val code = Regex("(?ms)^\\s*(`{3,}|~{3,}).*?^\\s*\\1|`[^`\\n]+`")

    /** Applies [transform] to every part of [text] outside code; the code spans are copied unchanged. */
    fun mapOutside(text: String, transform: (String) -> String): String {
        val out = StringBuilder(); var last = 0
        for (span in spans(text)) {
            out.append(transform(text.substring(last, span.first))).append(text, span.first, span.last + 1)
            last = span.last + 1
        }
        return out.append(transform(text.substring(last))).toString()
    }

    /** First index of [marker] at or after [from] that is outside code, or -1. */
    fun indexOutside(text: String, marker: String, from: Int = 0): Int {
        val inCode = spans(text); var index = text.indexOf(marker, from)
        while (index >= 0 && inCode.any { index in it }) index = text.indexOf(marker, index + 1)
        return index
    }

    fun isCode(text: String, index: Int): Boolean = spans(text).any { index in it }

    private fun spans(text: String): List<IntRange> = code.findAll(text).map { it.range }.toList()
}
