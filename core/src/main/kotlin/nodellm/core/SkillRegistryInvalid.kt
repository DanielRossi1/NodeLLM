package nodellm.core

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.io.File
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
            val array = parse(bytes)
            require(array.size() <= limit)
            array.map { element -> element.asJsonObject.also { obj -> require(obj.keySet().containsAll(keys) && (obj.keySet() - keys).all { it in optional }) }.let(entry) }
        } catch (error: Exception) { throw classify(error, registry) }

        /** Records that survived [salvage] and how many were dropped (a file that cannot be read at all counts as one). */
        class Salvage<T>(val kept: List<T>, val dropped: Int)

        /**
         * Tolerant read for write paths: valid records are kept, invalid ones (schema, size, or refused by [admit], which sees
         * the records kept so far: duplicates, budgets) are dropped. A missing file is empty; an unreadable one is dropped whole.
         * Only a count is logged, never record content.
         */
        fun <T> salvage(file: File, maxBytes: Long, registry: String, limit: Int, keys: Set<String>, optional: Set<String> = emptySet(),
                        admit: (List<T>, T) -> Boolean = { _, _ -> true }, entry: (JsonObject) -> T): Salvage<T> {
            if (!file.exists()) return Salvage(emptyList(), 0)
            val kept = ArrayList<T>(); var dropped = 0
            try {
                if (!file.isFile || file.length() > maxBytes) throw SkillRegistryInvalid(registry)
                val array = try { parse(file.readBytes()) } catch (error: Exception) { throw classify(error, registry) }
                for (element in array) {
                    try {
                        val obj = element.asJsonObject
                        require(obj.keySet().containsAll(keys) && (obj.keySet() - keys).all { it in optional })
                        val value = entry(obj)
                        if (kept.size < limit && admit(kept, value)) kept.add(value) else dropped++
                    } catch (error: Exception) { if (classify(error, registry) is SkillRegistryInvalid) dropped++ else throw error }
                }
            } catch (_: SkillRegistryInvalid) { kept.clear(); dropped = maxOf(dropped, 1) }
            if (dropped > 0) System.err.println("NodeLLM $registry: dropped $dropped invalid record(s) while rewriting")
            return Salvage(kept, dropped)
        }

        private fun parse(bytes: ByteArray) = JsonParser.parseString(Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()).asJsonArray

        // Only schema and encoding faults are classified; anything operational or unexpected propagates unchanged.
        private fun classify(error: Exception, registry: String): Exception =
            if (error is IllegalStateException || error is IllegalArgumentException || error is ArithmeticException ||
                error is UnsupportedOperationException || error is JsonParseException || error is CharacterCodingException) SkillRegistryInvalid(registry) else error
        fun string(value: JsonObject, key: String, maximum: Int): String = value.get(key).asJsonPrimitive
            .also { require(it.isString) }.asString.also { require(it.length <= maximum) }
        fun long(value: JsonObject, key: String): Long = value.get(key).asJsonPrimitive
            .also { require(it.isNumber) }.asBigDecimal.longValueExact().also { require(it >= 0) }
    }
}
