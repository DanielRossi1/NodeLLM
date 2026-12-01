package nodellm.gateway

import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.UUID

/** The saved document library index is malformed; its data remains untouched. */
internal class KnowledgeIndexInvalid : IllegalStateException(
    "The document library index cannot be read. Its files were preserved; nothing was changed.") {
    companion object {
        /** Strict, bounded schema read for the persisted library format. */
        fun parse(bytes: ByteArray): List<KnowledgeBase.Document> = try {
            require(bytes.size <= KnowledgeBase.MAX_INDEX_BYTES)
            val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            val array = JsonParser.parseString(text).asJsonArray
            require(array.size() <= KnowledgeBase.MAX_DOCUMENTS)
            array.map { element ->
                val entry = element.asJsonObject
                require(entry.keySet() == setOf("id", "name", "characters", "addedAt"))
                fun primitive(key: String) = entry.get(key).asJsonPrimitive
                require(primitive("id").isString && primitive("name").isString && primitive("characters").isNumber && primitive("addedAt").isNumber)
                val id = primitive("id").asString.also { require(UUID.fromString(it).toString() == it) }
                val name = primitive("name").asString.also { require(it.length <= 128) }
                val characters = primitive("characters").asBigDecimal.intValueExact()
                    .also { require(it in 0..KnowledgeBase.MAX_CHARACTERS) }
                val addedAt = primitive("addedAt").asBigDecimal.longValueExact().also { require(it >= 0) }
                KnowledgeBase.Document(id, name, characters, addedAt)
            }.also { documents -> require(documents.map { it.id }.toSet().size == documents.size) }
        } catch (error: Exception) {
            if (error is IllegalStateException || error is IllegalArgumentException || error is ArithmeticException ||
                error is JsonParseException || error is CharacterCodingException) throw KnowledgeIndexInvalid()
            else throw error
        }
    }
}
