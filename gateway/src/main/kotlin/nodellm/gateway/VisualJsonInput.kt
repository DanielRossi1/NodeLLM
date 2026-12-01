package nodellm.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Visual-only lexical contract mirrored by web/visual-json.js; never use Gson's lenient syntax. */
internal object VisualJsonInput {
    private val tokenPattern = Regex("""[{}\[\]:,]|true|false|null|-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?""")
    private data class Frame(val type: String, var state: String)

    fun objectFrom(source: String): JsonObject? = normalize(source)?.let {
        runCatching { JsonParser.parseString(it).asJsonObject }.getOrNull()
    }

    /** Only object-field separators, trailing commas, OR one missing root end; values stay literal. */
    fun normalize(source: String): String? {
        if (utf8Bytes(source) > 65_536) return null
        val tokens = mutableListOf<String>()
        var offset = 0
        while (offset < source.length) {
            if (source[offset] in " \t\r\n") { offset++; continue }
            val end = if (source[offset] == '"') stringEnd(source, offset)
                else tokenPattern.matchAt(source, offset)?.range?.last?.plus(1)
            if (end == null) return null
            tokens += source.substring(offset, end); offset = end
        }
        val stack = mutableListOf<Frame>()
        val out = mutableListOf<String>()
        var complete = false
        var changes = 0
        fun valueDone() { if (stack.isEmpty()) complete = true else stack.last().state = "comma" }
        for ((index, token) in tokens.withIndex()) {
            if (changes > 128) return null
            val top = stack.lastOrNull()
            val isKey = token.startsWith('"') && tokens.getOrNull(index + 1) == ":"
            if (top?.state == "comma" && top.type == "{" && isKey) {
                out += ","; top.state = "key"; changes++
            }
            if (token == "}" || token == "]") {
                if (top == null || top.type != if (token == "}") "{" else "[") return null
                if (out.lastOrNull() == ",") { out.removeAt(out.lastIndex); changes++ }
                else if (top.state != "comma" && !(top.state == "key" && top.type == "{") &&
                    !(top.state == "value" && top.type == "[")) return null
                stack.removeAt(stack.lastIndex); out += token; valueDone(); continue
            }
            if (token == ",") {
                if (top?.state != "comma") return null
                top.state = if (top.type == "{") "key" else "value"; out += token; continue
            }
            if (token == ":") {
                if (top?.state != "colon") return null
                top.state = "value"; out += token; continue
            }
            if (top?.state == "key") {
                if (!isKey) return null
                top.state = "colon"; out += token; continue
            }
            if (top != null && top.state != "value" || top == null && complete) return null
            out += token
            if (token == "{" || token == "[") {
                if (stack.size >= 16) return null
                stack += Frame(token, if (token == "{") "key" else "value")
            } else valueDone()
        }
        if (changes == 0 && stack.size == 1 && stack[0] == Frame("{", "comma") &&
            out.lastOrNull() in listOf("}", "]")) return source + "}"
        if (stack.isNotEmpty() || !complete || changes > 128) return null
        return if (changes == 0) source else out.joinToString("")
    }

    // Scan strings iteratively: a repeated Java regex alternation can overflow on legal 64 KiB strings.
    private fun stringEnd(source: String, start: Int): Int? {
        var index = start + 1
        while (index < source.length) {
            when (val char = source[index++]) {
                '"' -> return index
                '\\' -> {
                    if (index >= source.length) return null
                    val escape = source[index++]
                    if (escape == 'u') {
                        if (index + 4 > source.length) return null
                        repeat(4) { if (source[index++] !in "0123456789abcdefABCDEF") return null }
                    } else if (escape !in "\"\\/bfnrt") return null
                }
                else -> if (char < ' ') return null
            }
        }
        return null
    }

    // Match TextEncoder, including its U+FFFD replacement for an unpaired UTF-16 surrogate.
    private fun utf8Bytes(text: String): Int {
        var size = 0; var index = 0
        while (index < text.length) {
            val char = text[index++]
            size += when {
                char.code <= 0x7f -> 1
                char.code <= 0x7ff -> 2
                char.isHighSurrogate() && index < text.length && text[index].isLowSurrogate() -> { index++; 4 }
                else -> 3
            }
            if (size > 65_536) break
        }
        return size
    }
}
