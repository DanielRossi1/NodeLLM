package nodellm.gateway

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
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
    fun parse(text: String, maximum: Int = JsonDepth.MAXIMUM): JsonElement {
        walk(text, maximum)
        return JsonParser.parseString(text)
    }

    /** Throws JsonTooDeep past [maximum] and IllegalArgumentException for any non-strict or truncated input. */
    fun walk(text: String, maximum: Int = JsonDepth.MAXIMUM) {
        val reader = JsonReader(StringReader(text))
        reader.isLenient = false
        var depth = 0
        try {
            while (true) {
                when (reader.peek()) {
                    JsonToken.BEGIN_ARRAY -> { reader.beginArray(); if (++depth > maximum) throw JsonTooDeep(maximum) }
                    JsonToken.BEGIN_OBJECT -> { reader.beginObject(); if (++depth > maximum) throw JsonTooDeep(maximum) }
                    JsonToken.END_ARRAY -> { reader.endArray(); depth-- }
                    JsonToken.END_OBJECT -> { reader.endObject(); depth-- }
                    JsonToken.NAME -> reader.nextName()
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
