package nodellm.gateway

/**
 * Where the JSON object or array that starts at [from] ends. [end] is the exclusive end index, or -1 when the text stops first;
 * [inString] tells whether it stopped inside a string; [closers] are the brackets still open at that point, in the order that closes them.
 * Only brackets outside strings count; strict parsing judges the rest.
 */
internal class JsonExtent private constructor(val end: Int, val inString: Boolean, val closers: String = "") {
    companion object {
        fun of(text: String, from: Int): JsonExtent {
            val open = StringBuilder(); var inString = false; var escaped = false
            for (index in from until text.length) {
                val char = text[index]
                when {
                    inString -> when {
                        escaped -> escaped = false
                        char == '\\' -> escaped = true
                        char == '"' -> inString = false
                    }
                    char == '"' -> inString = true
                    char == '{' || char == '[' -> open.append(if (char == '{') '}' else ']')
                    char == '}' || char == ']' -> { open.setLength(maxOf(open.length - 1, 0)); if (open.isEmpty()) return JsonExtent(index + 1, false) }
                }
            }
            return JsonExtent(-1, inString, open.reversed().toString())
        }
    }
}
