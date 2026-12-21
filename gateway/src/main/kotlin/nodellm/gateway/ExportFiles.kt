package nodellm.gateway

import com.google.gson.JsonObject
private val UNSAFE_NAME = Regex("[^\\p{L}\\p{N} _-]+")

/**
 * A file the page made for the user to keep (a chart as PNG, an HTML block): validated before the phone saves it with
 * the system document picker or hands it to the share sheet. Only a few inert types, bounded size, a plain file name.
 */
object ExportFiles {
    data class Export(val share: Boolean, val name: String, val mime: String, val bytes: ByteArray)
    /** Allowed types and their extension: static pictures, the source text of a drawing, and an HTML page. Nothing executable. */
    val TYPES = mapOf("image/png" to "png", "image/svg+xml" to "svg", "text/html" to "html", "text/csv" to "csv", "text/plain" to "txt", "application/json" to "json")
    const val MAXIMUM_BYTES = 8 shl 20

    fun parse(message: JsonObject): Export {
        val action = message.get("action")?.asString
        require(action == "save" || action == "share") { "Unknown export action" }
        val mime = message.get("mime")?.asString ?: ""
        val extension = TYPES[mime] ?: throw IllegalArgumentException("This file type cannot be exported")
        val data = message.get("data")?.asString ?: ""
        require(data.length <= (MAXIMUM_BYTES / 3 + 1) * 4) { "The file is larger than 8 MiB" }
        val bytes = try { java.util.Base64.getDecoder().decode(data) } catch (_: IllegalArgumentException) { throw IllegalArgumentException("Invalid file data") }
        require(bytes.isNotEmpty() && bytes.size <= MAXIMUM_BYTES) { "The file is empty or larger than 8 MiB" }
        if (mime == "image/png") require(bytes.size > 8 && bytes.copyOf(8).contentEquals(PNG)) { "The image is not a PNG" }
        return Export(action == "share", name(message.get("name")?.asString ?: "", extension), mime, bytes)
    }
    /** Plain name with the type's extension: no path separators, control characters or leading dots. */
    fun name(raw: String, extension: String): String {
        val stem = raw.substringBeforeLast('.').replace(UNSAFE_NAME, "").trim().take(80).ifBlank { "nodellm" }
        return "$stem.$extension"
    }
    private val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
}
