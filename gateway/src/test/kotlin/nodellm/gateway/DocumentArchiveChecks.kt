package nodellm.gateway

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Regression for F4 (archive bombs in mimetype, ratio, entry count and total size) and F5 (XML DOCTYPE in any encoding). Fixtures are built in code. */
fun main() {
    val root = File(System.getProperty("java.io.tmpdir"), "document-archive-checks").apply { deleteRecursively(); mkdirs() }
    val docxXml = "<w:document><w:body><w:p><w:r><w:t>Relazione</w:t></w:r><w:r><w:tab/><w:t>annuale</w:t></w:r></w:p><w:p><w:r><w:t>Fatturato 42</w:t></w:r></w:p></w:body></w:document>"
    val odtXml = "<office:document-content><office:body><office:text><text:h>Titolo</text:h><text:p>Uno<text:s text:c=\"2\"/>due</text:p></office:text></office:body></office:document-content>"

    fun file(name: String, bytes: ByteArray) = root.resolve(name).apply { writeBytes(bytes) }
    fun zip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val buffer = java.io.ByteArrayOutputStream()
        ZipOutputStream(buffer).use { out -> entries.forEach { (name, data) -> out.putNextEntry(ZipEntry(name)); out.write(data); out.closeEntry() } }
        return buffer.toByteArray()
    }
    fun random(size: Int) = ByteArray(size).also { java.util.Random(7).nextBytes(it) }
    /** Rewrites the uncompressed size in the central directory of a one-entry zip, as a hostile archive may do. */
    fun lieAboutSize(bytes: ByteArray, declared: Int): ByteArray {
        val at = (0 until bytes.size - 4).first { bytes[it] == 0x50.toByte() && bytes[it + 1] == 0x4B.toByte() && bytes[it + 2] == 0x01.toByte() && bytes[it + 3] == 0x02.toByte() }
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(at + 24, declared)
        return bytes
    }
    fun docx(xml: ByteArray) = file("doc-${xml.size}-${xml.contentHashCode()}.docx", zip(listOf("word/document.xml" to xml)))
    fun utf16(text: String) = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
    /** Runs [block], which must reject the document, and returns the message. */
    fun rejection(block: () -> Unit): String {
        val error = runCatching(block).exceptionOrNull()
        check(error is DocumentRejected) { "Expected DocumentRejected, got $error" }
        return error.message.orEmpty()
    }
    fun extract(target: File, limits: ArchiveLimits = ArchiveLimits()) = DocumentText.extract(target, AttachmentSniffer.detect(target)!!.mime, 1000, limits).text

    // Normal documents still extract, with default limits.
    val docxFile = file("normal.docx", zip(listOf("[Content_Types].xml" to "<Types/>".toByteArray(), "word/document.xml" to docxXml.toByteArray())))
    check(extract(docxFile) == "Relazione\tannuale\nFatturato 42")
    val odtFile = file("normal.odt", zip(listOf("mimetype" to ArchiveGuard.ODT_MIME.toByteArray(), "content.xml" to odtXml.toByteArray())))
    check(extract(odtFile) == "Titolo\nUno  due")
    check(extract(file("utf16-plain.docx", zip(listOf("word/document.xml" to utf16("<w:document><w:t>Ciao mondo</w:t></w:document>"))))) == "Ciao mondo")

    // F5: a DOCTYPE is refused whatever the byte encoding, including UTF-16 with BOM.
    val entityXml = "<?xml version=\"1.0\" encoding=\"UTF-16\"?><!DOCTYPE d [<!ENTITY e \"boom\">]><w:document><w:body><w:p><w:r><w:t>&e;</w:t></w:r></w:p></w:body></w:document>"
    check(rejection { extract(file("utf16-doctype.docx", zip(listOf("word/document.xml" to utf16(entityXml))))) }.isNotEmpty())
    check(rejection { extract(file("utf8-doctype.docx", zip(listOf("word/document.xml" to entityXml.replace("UTF-16", "UTF-8").toByteArray())))) }.isNotEmpty())
    val external = "<!DOCTYPE d SYSTEM \"file:///etc/passwd\"><w:document><w:t>&x;</w:t></w:document>"
    check(rejection { extract(docx(external.toByteArray())) }.isNotEmpty())
    check(rejection { extract(file("odt-doctype.odt", zip(listOf("mimetype" to ArchiveGuard.ODT_MIME.toByteArray(), "content.xml" to utf16("<!DOCTYPE o><office:document-content/>"))))) }.isNotEmpty())

    // F4: zip bomb with a huge mimetype part, rejected by the mimetype cap before any ODT detection.
    val bigMimetype = file("bomb-mimetype.odt", zip(listOf("mimetype" to random(2 shl 20))))
    check("mimetype" in rejection { AttachmentSniffer.detect(bigMimetype) }) { "mimetype cap" }
    // Lying central directory: declared 10 bytes, real stream 2 MiB. The reader must count real bytes and stop at the cap.
    val liar = file("lying-mimetype.odt", lieAboutSize(zip(listOf("mimetype" to random(2 shl 20))), 10))
    check("exceeds" in rejection { AttachmentSniffer.detect(liar) }) { "streamed cap" }
    val liarXml = file("lying-document.docx", lieAboutSize(zip(listOf("word/document.xml" to ("<w:document><w:t>" + "x".repeat(4000) + "</w:t></w:document>").toByteArray())), 50))
    check("exceeds" in rejection { extract(liarXml, ArchiveLimits(maxEntryBytes = 100)) }) { "streamed document cap" }
    // High ratio entry: 2 MiB of spaces deflates far beyond the default 100:1 limit.
    val ratio = docx(("<w:document>" + " ".repeat(2 shl 20) + "</w:document>").toByteArray())
    check("abnormal compression" in rejection { AttachmentSniffer.detect(ratio) }) { "ratio" }
    // Many entries: one more than the default maximum.
    val many = file("many.docx", zip(listOf("word/document.xml" to docxXml.toByteArray()) + (1..2000).map { "p$it.xml" to ByteArray(1) }))
    check("parts" in rejection { AttachmentSniffer.detect(many) }) { "entry count" }
    // Total decompressed budget and per-entry cap, with small explicit limits.
    check("expands" in rejection { extract(docxFile, ArchiveLimits(maxTotalBytes = 10)) }) { "total" }
    check("larger than" in rejection { extract(docxFile, ArchiveLimits(maxEntryBytes = 10)) }) { "entry" }

    // F6: text:s expansion is capped while parsing, not after building the whole text.
    val spaces = (0 until 200_000).joinToString("") { "<text:s text:c=\"64\" a=\"$it\"/>" }
    val spacesXml = "<office:document-content><office:body><office:text><text:p>$spaces</text:p></office:text></office:body></office:document-content>"
    val spacesMessage = rejection { extract(file("odt-spaces.odt", zip(listOf("mimetype" to ArchiveGuard.ODT_MIME.toByteArray(), "content.xml" to spacesXml.toByteArray())))) }
    check("too long" in spacesMessage) { "text:s expansion capped during parse: $spacesMessage" }

    root.deleteRecursively()
    println("Document archive checks passed: mimetype cap, streamed byte caps, ratio, entry count, total budget, UTF-8/UTF-16 DOCTYPE and external entities refused, normal DOCX/ODT extracted")
}
