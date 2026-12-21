package nodellm.gateway

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.Reader
import java.io.StringReader

/** Nesting beyond the limit; a subclass of IllegalArgumentException so generic handlers still reject the input. */
class JsonTooDeep(maximum: Int) : IllegalArgumentException("JSON nesting exceeds $maximum levels.")

/**
 * The only parser for request bodies and model-produced arguments. It accepts RFC 8259 syntax only: single quotes,
 * unquoted names and other lenient forms are rejected by JsonReader in strict mode. The depth walk is iterative and
 * runs over the same strict token stream before Gson builds the tree, so recursion is bounded by [JsonDepth.MAXIMUM].
 */
internal object StrictJson {
    /** Validates syntax and depth, then builds the tree. Throws JsonTooDeep or IllegalArgumentException. */
    fun parse(text: String, maximum: Int = JsonDepth.MAXIMUM, rejectDuplicateNames: Boolean = false): JsonElement {
        walk(StringReader(text), maximum, rejectDuplicateNames)
        return JsonParser.parseString(text)
    }

    /** As [parse] over UTF-8 bytes: both passes read the same array, so no String copy of the document is made. */
    fun parse(bytes: ByteArray, maximum: Int = JsonDepth.MAXIMUM): JsonElement {
        walk(InputStreamReader(ByteArrayInputStream(bytes), Charsets.UTF_8), maximum)
        return JsonParser.parseReader(InputStreamReader(ByteArrayInputStream(bytes), Charsets.UTF_8))
    }

    /** Throws JsonTooDeep past [maximum] and IllegalArgumentException for any non-strict or truncated input. */
    fun walk(text: String, maximum: Int = JsonDepth.MAXIMUM) = walk(StringReader(text), maximum, false)

    /** With [rejectDuplicateNames] a repeated member name inside one object is invalid, as Gson would silently keep the last value. */
    private fun walk(source: Reader, maximum: Int, rejectDuplicateNames: Boolean = false) {
        val reader = JsonReader(source)
        reader.isLenient = false
        var depth = 0
        val names = ArrayDeque<MutableSet<String>?>()
        try {
            while (true) {
                when (reader.peek()) {
                    JsonToken.BEGIN_ARRAY -> { reader.beginArray(); names.addLast(null); if (++depth > maximum) throw JsonTooDeep(maximum) }
                    JsonToken.BEGIN_OBJECT -> { reader.beginObject(); names.addLast(HashSet()); if (++depth > maximum) throw JsonTooDeep(maximum) }
                    JsonToken.END_ARRAY -> { reader.endArray(); names.removeLast(); depth-- }
                    JsonToken.END_OBJECT -> { reader.endObject(); names.removeLast(); depth-- }
                    JsonToken.NAME -> { val name = reader.nextName(); if (rejectDuplicateNames && !names.last()!!.add(name)) throw IllegalArgumentException("Duplicate JSON member name") }
                    JsonToken.STRING, JsonToken.NUMBER -> reader.nextString()
                    JsonToken.BOOLEAN -> reader.nextBoolean()
                    JsonToken.NULL -> reader.nextNull()
                    JsonToken.END_DOCUMENT -> return
                    null -> throw IllegalArgumentException("Invalid JSON")
                }
            }
        } catch (error: IOException) {
            throw IllegalArgumentException("Invalid JSON", error)
        } catch (error: IllegalStateException) {
            throw IllegalArgumentException("Invalid JSON", error)
        }
    }
}
