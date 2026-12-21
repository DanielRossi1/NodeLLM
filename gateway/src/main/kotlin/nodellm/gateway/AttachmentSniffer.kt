package nodellm.gateway

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipFile

/** Recognizes attachments from their bytes and structure; names and declared types are ignored. */
object AttachmentSniffer {
    data class Type(val kind: String, val mime: String)
    private const val MIMETYPE_BYTES = 256L
    private const val MAX_TEXT_BYTES = 16L shl 20
    private const val TEXT_CHUNK_BYTES = 8192

    private fun ByteArray.starts(vararg bytes: Int) = size >= bytes.size && bytes.indices.all { this[it] == bytes[it].toByte() }

    /** The MIME type of a PNG, JPEG or WebP image from its first bytes, or null for anything else. */
    fun imageMime(head: ByteArray): String? = when {
        head.starts(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> "image/png"
        head.starts(0xFF, 0xD8, 0xFF) -> "image/jpeg"
        head.starts(0x52, 0x49, 0x46, 0x46) && head.size >= 12 && String(head, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
        else -> null
    }

    fun detect(file: File): Type? {
        val head = file.inputStream().use { input -> ByteArray(16).let { it.copyOf(maxOf(0, input.read(it))) } }
        imageMime(head)?.let { return Type("image", it) }
        return when {
            head.starts(0x25, 0x50, 0x44, 0x46, 0x2D) -> Type("document", "application/pdf")
            head.starts(0x50, 0x4B, 0x03, 0x04) -> office(file)
            text(file) -> Type("document", "text/plain")
            else -> null
        }
    }

    /** Only the ODT `mimetype` part is read, through a byte cap; archive limits reject bombs before any part is read. */
    private fun office(file: File): Type? {
        val zip = runCatching { ZipFile(file) }.getOrNull() ?: return null
        return try {
            zip.use { archive ->
                ArchiveGuard.check(archive)
                when {
                    archive.getEntry("word/document.xml") != null -> Type("document", "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                    odtMimetype(archive) -> Type("document", ArchiveGuard.ODT_MIME)
                    else -> null
                }
            }
        } catch (_: IOException) {
            null
        }
    }

    private fun odtMimetype(archive: ZipFile): Boolean =
        ArchiveGuard.open(archive, "mimetype", MIMETYPE_BYTES)?.use { it.readBytes().toString(Charsets.US_ASCII).trim() == ArchiveGuard.ODT_MIME } == true

    /** Strict UTF-8 streamed through a small buffer: no NUL, not blank, and almost no control characters (tabs and newlines are fine). */
    fun text(file: File, chunkBytes: Int = TEXT_CHUNK_BYTES): Boolean {
        if (file.length() > MAX_TEXT_BYTES) return false
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        // Leftover of an unfinished sequence is at most 3 bytes: reserving room for it keeps every read non-empty.
        val bytes = ByteBuffer.allocate(chunkBytes + 4)
        val chars = CharBuffer.allocate(chunkBytes + 4)
        val stats = TextStats()
        file.inputStream().use { input ->
            var end = false
            while (!end) {
                val count = input.read(bytes.array(), bytes.position(), minOf(bytes.remaining(), chunkBytes))
                if (count < 0) end = true else bytes.position(bytes.position() + count)
                bytes.flip()
                if (decoder.decode(bytes, chars, end).isError) return false
                chars.flip()
                if (!stats.add(chars)) return false
                chars.clear()
                bytes.compact()
            }
            // After compact() the limit is the capacity, so leftovers are the position, not hasRemaining().
            if (decoder.flush(chars).isError || bytes.position() != 0) return false
            chars.flip()
            if (!stats.add(chars)) return false
        }
        return stats.acceptable()
    }

    /** Running character counts for [text]; one chunk at a time, so memory does not grow with the file. */
    private class TextStats {
        private var length = 0L
        private var control = 0L
        private var content = false

        /** False as soon as a NUL appears. */
        fun add(chars: CharBuffer): Boolean {
            while (chars.hasRemaining()) {
                val c = chars.get()
                length++
                if (c == '\u0000') return false
                if (c < ' ' && c != '\n' && c != '\r' && c != '\t') control++
                if (!c.isWhitespace()) content = true
            }
            return true
        }

        fun acceptable() = content && control * 100 < length
    }
}
