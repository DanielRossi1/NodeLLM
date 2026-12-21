package nodellm.gateway

/**
 * Reasoning markers and removal. The same two markers serve every model family the app runs: a template may open `<think>`
 * itself (prefilled), so the output then starts inside the block with no opening tag. Measured on MiniCPM5 (17 October):
 * resending earlier turns' reasoning cost 1000–1500 prompt tokens per turn without being needed for the answer.
 */
object ReasoningText {
    const val OPEN = "<think>"
    const val CLOSE = "</think>"

    /** An earlier turn as the installed templates show it to the model: `content.split('</think>')[-1]`. */
    fun strip(content: String): String {
        val end = content.lastIndexOf(CLOSE)
        if (end >= 0) return content.substring(end + CLOSE.length).trimStart()
        return if (content.trimStart().startsWith(OPEN)) "" else content
    }

    /**
     * Index of the closing marker that ends a reasoning prefix, or -1. The single split rule for every consumer: when the output opens
     * with `<think>`, or the template prefilled it, the reasoning ends at the first closing marker outside code. Without either,
     * no split happens and a closing marker is an orphan, dropped from the visible text.
     */
    fun prefixEnd(text: String, prefilled: Boolean = false): Int {
        val explicit = text.startsWith(OPEN)
        if (!explicit && !prefilled) return -1
        val close = CodeSpans.indexOutside(text, CLOSE, if (explicit) OPEN.length else 0)
        return if (close >= 0 && (explicit || OPEN !in text.substring(0, close))) close else -1
    }

    /**
     * The visible answer for this output: the text after its reasoning prefix, without orphan reasoning markers and without
     * orphan protocol tags (a trailing `</tool_call>`). Code keeps its text, as in [ProtocolMarkers].
     */
    fun answer(content: String, prefilled: Boolean = false): String {
        val text = content.trim(); val close = prefixEnd(text, prefilled)
        val visible = if (close >= 0) stripOrphans(text.substring(close + CLOSE.length)).trim()
            else if (text.startsWith(OPEN)) "" else stripOrphans(text)
        return ProtocolMarkers.strip(visible).trim()
    }

    /**
     * The reasoning written so far when the output stops inside its reasoning block: the block is open (explicit marker or template
     * prefill) and its closing marker never came. Null when the output has a complete reasoning prefix or no reasoning block. Used
     * only for a cut by the output limit: the same rule as the web client's `prefilled && stopped`, so a cut prefilled block is never an answer.
     */
    fun cutInside(raw: String, prefilled: Boolean = false): String? {
        val text = raw.trim()
        if (prefixEnd(text, prefilled) >= 0) return null
        return when { text.startsWith(OPEN) -> text.removePrefix(OPEN).trim(); prefilled -> text; else -> null }
    }

    /**
     * A reply repeated verbatim across a stray closing marker (`X</think>X`, no opening marker) is one answer, not two.
     * Returns that single copy, or null when the output has no such repetition.
     */
    fun repeatedAcrossClose(raw: String): String? {
        val close = CodeSpans.indexOutside(raw, CLOSE, 0)
        if (close < 0 || raw.trimStart().startsWith(OPEN)) return null
        val before = raw.substring(0, close).trim(); val after = raw.substring(close + CLOSE.length).trim()
        return if (before.isNotEmpty() && before == after) after else null
    }

    /** Visible text without reasoning markers outside code: a closing marker is always an orphan here, an opening one only when unpaired. */
    fun stripOrphans(text: String): String = CodeSpans.mapOutside(text, ::removeMarkers)

    /** Removes reasoning markers from one part of text; a complete `<think>…</think>` pair is kept as written. Linear scan: a regex rescans to end-of-text per unmatched opening tag. */
    fun removeMarkers(part: String): String {
        val out = StringBuilder(part.length); var i = 0
        while (i < part.length) {
            val open = part.indexOf(OPEN, i); val close = part.indexOf(CLOSE, i)
            when {
                open < 0 && close < 0 -> { out.append(part, i, part.length); break }
                close >= 0 && (open < 0 || close < open) -> { out.append(part, i, close); i = close + CLOSE.length }
                else -> {
                    val end = part.indexOf(CLOSE, open + OPEN.length)
                    if (end < 0) { out.append(part, i, open); i = open + OPEN.length }
                    else { out.append(part, i, end + CLOSE.length); i = end + CLOSE.length }
                }
            }
        }
        return out.toString()
    }
}
