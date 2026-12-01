package nodellm.gateway

import java.io.InputStream
import java.util.Collections
import java.util.zip.ZipFile

/** Hard caps for office archives: entry count, declared decompressed total, per-entry ratio and per-entry bytes read. */
data class ArchiveLimits(
    val maxEntries: Int = 2000,
    val maxTotalBytes: Long = 64L shl 20,
    val maxEntryBytes: Long = 32L shl 20,
    val maxRatio: Long = 100,
)

/** Validates archive metadata before any entry is read; entries are only opened through a byte cap that counts real bytes. */
object ArchiveGuard {
    const val ODT_MIME = "application/vnd.oasis.opendocument.text"

    fun check(zip: ZipFile, limits: ArchiveLimits = ArchiveLimits()) {
        val entries = Collections.list(zip.entries())
        if (entries.size > limits.maxEntries) throw DocumentRejected("The document has more than ${limits.maxEntries} parts and was rejected for safety.")
        var total = 0L
        for (entry in entries) {
            if (entry.size < 0 || entry.compressedSize < 0) throw DocumentRejected("The document has a part of unknown size and was rejected for safety.")
            total += entry.size
            if (total > limits.maxTotalBytes) throw DocumentRejected("The document expands beyond ${limits.maxTotalBytes shr 20} MiB and was rejected for safety.")
            if (entry.size > entry.compressedSize * limits.maxRatio)
                throw DocumentRejected("The document has abnormal compression in ${entry.name} and was rejected for safety.")
        }
    }

    /** Opens [name] through a stream that fails once more than [cap] bytes are read; the declared size is only a fast path. Null when absent. */
    fun open(zip: ZipFile, name: String, cap: Long): InputStream? {
        val entry = zip.getEntry(name) ?: return null
        if (entry.size > cap) throw DocumentRejected("Document part $name is larger than $cap bytes and was rejected for safety.")
        return Capped(zip.getInputStream(entry), cap, name)
    }

    private class Capped(private val input: InputStream, private val cap: Long, private val name: String) : InputStream() {
        private var count = 0L

        override fun read(): Int = input.read().also { if (it >= 0) count(1) }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = input.read(buffer, offset, length).also { if (it > 0) count(it.toLong()) }
        override fun close() = input.close()

        private fun count(bytes: Long) {
            count += bytes
            if (count > cap) throw DocumentRejected("Document part $name exceeds $cap bytes and was rejected for safety.")
        }
    }
}
