package nodellm.gateway

/**
 * Where the JSON object or array that starts at [from] ends. [end] is the exclusive end index, or -1 when the text stops first;
 * [inString] tells whether it stopped inside a string. Only brackets outside strings count; strict parsing judges the rest.
 */
internal class JsonExtent private constructor(val end: Int, val inString: Boolean) {
    companion object {
        fun of(text: String, from: Int): JsonExtent {
            var depth = 0; var inString = false; var escaped = false
            for (index in from until text.length) {
                val char = text[index]
                when {
                    inString -> when {
                        escaped -> escaped = false
                        char == '\\' -> escaped = true
                        char == '"' -> inString = false
                    }
                    char == '"' -> inString = true
                    char == '{' || char == '[' -> depth++
                    char == '}' || char == ']' -> if (--depth == 0) return JsonExtent(index + 1, false)
                }
            }
            return JsonExtent(-1, inString)
        }
    }
}
