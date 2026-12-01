package nodellm.core

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** A saved skills registry is unreadable or malformed. Its file is preserved; only the skills it holds are unavailable. */
class SkillRegistryInvalid(registry: String) : IllegalStateException(
    "The $registry cannot be read. Its file was preserved; the skills it holds stay unavailable until it is restored.") {
    companion object {
        /** Strict read: UTF-8, a JSON array of at most [limit] objects with [keys] and, at most, [optional] keys; [entry] validates each one. */
        fun <T> entries(bytes: ByteArray, registry: String, limit: Int, keys: Set<String>, optional: Set<String> = emptySet(),
                        entry: (JsonObject) -> T): List<T> = try {
            val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            val array = JsonParser.parseString(text).asJsonArray
            require(array.size() <= limit)
            array.map { element -> element.asJsonObject.also { obj -> require(obj.keySet().containsAll(keys) && (obj.keySet() - keys).all { it in optional }) }.let(entry) }
        } catch (error: Exception) {
            // Only schema and encoding faults are classified; anything operational or unexpected propagates unchanged.
            throw if (error is IllegalStateException || error is IllegalArgumentException || error is ArithmeticException ||
                error is UnsupportedOperationException || error is JsonParseException || error is CharacterCodingException) SkillRegistryInvalid(registry) else error
        }
        fun string(value: JsonObject, key: String, maximum: Int): String = value.get(key).asJsonPrimitive
            .also { require(it.isString) }.asString.also { require(it.length <= maximum) }
        fun long(value: JsonObject, key: String): Long = value.get(key).asJsonPrimitive
            .also { require(it.isNumber) }.asBigDecimal.longValueExact().also { require(it >= 0) }
    }
}
