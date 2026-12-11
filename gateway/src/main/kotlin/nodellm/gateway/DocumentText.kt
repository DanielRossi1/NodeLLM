package nodellm.gateway

import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.File
import java.util.zip.ZipFile
private val BLANK_RUN = Regex("\n{3,}")

data class ExtractedText(val text: String, val pages: Int? = null)
class DocumentRejected(message: String) : IllegalArgumentException(message)

/** Plain text, DOCX and ODT extraction with archive caps, bounded reads and XML without DTDs. */
object DocumentText {
    private const val MAX_TEXT_CHARACTERS = 8_000_000

    fun extract(file: File, mime: String, characters: Int, limits: ArchiveLimits = ArchiveLimits()): ExtractedText {
        val text = when (mime) {
            "text/plain" -> BoundedText.read(file, characters) ?: throw tooLong(characters)
            ArchiveGuard.ODT_MIME -> xml(file, "content.xml", setOf("text:p", "text:h"), mapOf("text:tab" to "\t", "text:line-break" to "\n", "text:s" to " "), null, limits)
            else -> xml(file, "word/document.xml", setOf("w:p"), mapOf("w:tab" to "\t", "w:br" to "\n", "w:cr" to "\n"), "w:t", limits)
        }.trim()
        if (text.isEmpty()) throw DocumentRejected("The document contains no readable text.")
        if (text.length > characters) throw tooLong(characters)
        return ExtractedText(text)
    }

    private fun tooLong(characters: Int) = DocumentRejected("The document exceeds ${characters / 1000} thousand text characters.")

    /** Collects character data (only inside [textTag] when given), with a newline after each block element. */
    private fun xml(file: File, entryName: String, blocks: Set<String>, inline: Map<String, String>, textTag: String?, limits: ArchiveLimits): String =
        ZipFile(file).use { zip ->
            ArchiveGuard.check(zip, limits)
            val input = ArchiveGuard.open(zip, entryName, limits.maxEntryBytes)
                ?: throw DocumentRejected("Incomplete document: $entryName is missing.")
            val output = StringBuilder()
            fun appendInline(value: String) {
                if (output.length + value.length > MAX_TEXT_CHARACTERS) throw DocumentRejected("Document text is too long.")
                output.append(value)
            }
            val handler = object : DefaultHandler() {
                override fun resolveEntity(publicId: String?, systemId: String?) = throw DocumentRejected("External entities are not allowed.")
                var inside = textTag == null
                override fun startElement(uri: String, local: String, name: String, attributes: Attributes) {
                    if (name == textTag) inside = true
                    inline[name]?.let { appendInline(if (name == "text:s") " ".repeat((attributes.getValue("text:c")?.toIntOrNull() ?: 1).coerceIn(1, 64)) else it) }
                }
                override fun endElement(uri: String, local: String, name: String) {
                    if (name == textTag) inside = false
                    if (name in blocks) appendInline("\n")
                }
                override fun characters(chars: CharArray, start: Int, length: Int) {
                    if (inside) output.appendRange(chars, start, start + length)
                    if (output.length > MAX_TEXT_CHARACTERS) throw DocumentRejected("Document text is too long.")
                }
            }
            input.use { SafeXml.parse(it, handler) }
            output.toString().lines().joinToString("\n") { it.trimEnd() }.replace(BLANK_RUN, "\n\n")
        }
}
