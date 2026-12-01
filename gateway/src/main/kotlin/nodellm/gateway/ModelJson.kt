package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.StringReader

/**
 * JSON written for the model to read (tool results, schemas, corrections). Gson's default HTML escaping turns `=`, `<`,
 * `>`, `&` and `'` into =-style sequences, which the model reads literally: code in a file it just read looked
 * corrupted (17 October, phone). Still valid JSON; only the HTML-safe escapes are off.
 *
 * [parse] reads JSON written by the model: Gson's lenient syntax is kept (unquoted keys, single quotes), and the depth
 * is limited on the same lenient token stream before Gson recurses. HTTP request bodies never use it (see StrictJson).
 */
object ModelJson {
    val gson: Gson = GsonBuilder().disableHtmlEscaping().create()
    fun write(value: Any?): String = gson.toJson(value)

    /** Validates lenient syntax and depth, then builds the tree. Throws JsonTooDeep or IllegalArgumentException. */
    fun parse(text: String, maximum: Int = JsonDepth.MAXIMUM): JsonElement {
        walk(text, maximum)
        return JsonParser.parseString(text)
    }

    /** Iterative walk over the lenient token stream: JsonTooDeep past [maximum], IllegalArgumentException for garbage. */
    internal fun walk(text: String, maximum: Int = JsonDepth.MAXIMUM) {
        val reader = JsonReader(StringReader(text))
        reader.isLenient = true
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
