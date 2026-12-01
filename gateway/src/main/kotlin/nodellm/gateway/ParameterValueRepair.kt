package nodellm.gateway

/**
 * Makes the raw text of MiniCPM parameter values well-formed XML. Code such as `a < b` or `x && y`, and markup written as
 * content, become character data: `<` and bare `&` are escaped, while references already written, CDATA sections and every
 * tag outside a value stay as they are. Used only after the strict parse fails, so valid calls keep their exact meaning.
 * Null when a value has no closing tag inside its own call (truncated or unterminated output).
 */
internal object ParameterValueRepair {
    private val startTag = Regex("<param\\s[^<>]*>")
    private val closeTag = Regex("</param\\s*>")
    /** What must follow a value's closing tag: the next parameter or the end of the call. */
    private val valueEnd = Regex("\\s*(<param\\s|</function\\s*>|\\z)")
    private val reference = Regex("amp|lt|gt|quot|apos|#[0-9]{1,7}|#x[0-9a-fA-F]{1,6}")
    private const val REFERENCE_SCAN = 11

    fun escape(text: String): String? {
        val out = StringBuilder(text.length + 64)
        var cursor = 0
        while (true) {
            val start = startTag.find(text, cursor) ?: break
            val valueStart = start.range.last + 1
            val close = valueClose(text, valueStart) ?: return null
            out.append(text, cursor, valueStart).append(escapeValue(text.substring(valueStart, close.first)) ?: return null)
            cursor = close.first
        }
        return out.append(text, cursor, text.length).toString()
    }

    /** The first `</param>` followed by the next parameter or the end of the call. Markup such as `</param>` or `</function>`
     *  written inside code is therefore value text, not the end of the value. */
    private fun valueClose(text: String, from: Int): IntRange? {
        var match = closeTag.find(text, from)
        while (match != null) {
            if (valueEnd.matchAt(text, match.range.last + 1) != null) return match.range
            match = closeTag.find(text, match.range.first + 1)
        }
        return null
    }

    private fun escapeValue(value: String): String? {
        val out = StringBuilder(value.length + 16)
        var cursor = 0
        while (cursor < value.length) {
            val cdata = value.indexOf("<![CDATA[", cursor)
            if (cdata < 0) { out.append(escapeText(value.substring(cursor))); break }
            out.append(escapeText(value.substring(cursor, cdata)))
            val end = value.indexOf("]]>", cdata + 9).takeIf { it >= 0 } ?: return null
            out.append(value, cdata, end + 3)
            cursor = end + 3
        }
        return out.toString()
    }

    private fun escapeText(plain: String): String {
        val out = StringBuilder(plain.length + 16)
        var index = 0
        while (index < plain.length) {
            val c = plain[index]
            if (c == '<') out.append("&lt;")
            // "]]>" may not appear in character data: the closing '>' is escaped.
            else if (c == '>' && out.endsWith("]]")) out.append("&gt;")
            else if (c == '&') {
                val end = plain.substring(index, minOf(plain.length, index + REFERENCE_SCAN)).indexOf(';')
                if (end > 1 && reference.matches(plain.substring(index + 1, index + end))) { out.append(plain, index, index + end + 1); index += end }
                else out.append("&amp;")
            } else out.append(c)
            index++
        }
        return out.toString()
    }
}
