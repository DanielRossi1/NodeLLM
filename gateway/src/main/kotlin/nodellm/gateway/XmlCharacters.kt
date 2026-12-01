package nodellm.gateway

/** XML 1.0 cannot carry most control characters, so a raw one in a value would refuse the whole call. */
internal object XmlCharacters {
    /** Replaces each code point XML 1.0 forbids with U+FFFD; returns the text and how many were replaced. */
    fun replaceInvalid(text: String): Pair<String, Int> {
        if (text.none { it < ' ' && it != '\t' && it != '\n' && it != '\r' || it in '￾'..'￿' || it in '\uD800'..'\uDFFF' }) return text to 0
        val out = StringBuilder(text.length)
        var replaced = 0
        var index = 0
        while (index < text.length) {
            val code = text.codePointAt(index)
            if (code == 0x9 || code == 0xA || code == 0xD || code in 0x20..0xD7FF || code in 0xE000..0xFFFD || code in 0x10000..0x10FFFF) out.appendCodePoint(code)
            else { out.append('�'); replaced++ }
            index += Character.charCount(code)
        }
        return out.toString() to replaced
    }
}
