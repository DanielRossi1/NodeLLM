package nodellm.core

import java.util.Base64

/** Lossless list-of-strings encoding for small persisted records: "count:" then each field base64 encoded, joined by ':'. */
object FieldCodec {
    fun encode(fields: List<String>): String =
        "${fields.size}:" + fields.joinToString(":") { Base64.getEncoder().encodeToString(it.toByteArray(Charsets.UTF_8)) }

    fun decode(text: String): List<String> {
        val separator = text.indexOf(':')
        require(separator > 0) { "Malformed record field list" }
        val count = text.substring(0, separator).toIntOrNull() ?: throw IllegalArgumentException("Malformed record field count")
        if (count == 0) return emptyList()
        val parts = text.substring(separator + 1).split(':')
        require(parts.size == count) { "Record field count does not match" }
        return parts.map { String(Base64.getDecoder().decode(it), Charsets.UTF_8) }
    }
}
