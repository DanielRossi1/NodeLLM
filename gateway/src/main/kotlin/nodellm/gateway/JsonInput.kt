package nodellm.gateway

import com.google.gson.JsonObject
import java.nio.ByteBuffer

object JsonInput {
    fun objectFrom(body: ByteArray, maximumBytes: Int = 65_536): JsonObject {
        require(body.size <= maximumBytes)
        val text = try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString() }
            catch (_: java.nio.charset.CharacterCodingException) { throw InvalidField("The body must be UTF-8 text.") }
        val element = try { StrictJson.parse(text) } catch (error: JsonTooDeep) { throw error }
            catch (_: RuntimeException) { throw InvalidField("The body must be one strict JSON document (RFC 8259): no comments, single quotes or trailing commas.") }
        if (!element.isJsonObject) throw InvalidField("The body must be a JSON object, for example {\"model\": ...}.")
        return element.asJsonObject
    }
}
