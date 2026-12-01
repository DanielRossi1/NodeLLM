package nodellm.gateway

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * Strict reader for project archives. It reads the central directory, so Unix modes (symlinks, devices) are visible.
 * ZIP64, encryption, split archives and methods other than stored or deflated are refused. Each entry is inflated no
 * further than its declared size, and a file that compresses implausibly well (above 100:1) is refused as a bomb.
 */
internal object ProjectZipReader {
    private const val END_RECORD = 0x06054b50
    private const val CENTRAL_HEADER = 0x02014b50
    private const val LOCAL_HEADER = 0x04034b50
    private const val MAX_RATIO = 100
    private const val RATIO_EXEMPT_BYTES = 1024
    private const val UNIX_HOST = 3
    private const val MODE_TYPE = 0xF000
    private const val MODE_FILE = 0x8000
    private const val MODE_DIRECTORY = 0x4000

    fun read(bytes: ByteArray): List<ArchivedFile> = try {
        parse(bytes)
    } catch (_: IndexOutOfBoundsException) {
        throw IllegalArgumentException("The archive is damaged or is not a ZIP file")
    }

    private fun parse(bytes: ByteArray): List<ArchivedFile> {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val end = endRecord(buffer)
        require(buffer.u16(end + 4) == 0 && buffer.u16(end + 6) == 0) { "Split archives are not supported" }
        val count = buffer.u16(end + 10)
        val directorySize = buffer.u32(end + 12)
        val directoryOffset = buffer.u32(end + 16)
        if (count == 0xFFFF || directorySize == 0xFFFFFFFFL || directoryOffset == 0xFFFFFFFFL) throw IllegalArgumentException("ZIP64 archives are not supported")
        if (count > ProjectLimits.MAX_ARCHIVE_ENTRIES) throw ProjectLimit("The archive has more entries than a project can hold")
        require(directoryOffset + directorySize <= end) { "The archive directory is damaged" }
        var position = directoryOffset.toInt()
        val names = HashSet<String>()
        val files = ArrayList<ArchivedFile>()
        var total = 0L
        repeat(count) {
            require(buffer.u32(position) == CENTRAL_HEADER.toLong()) { "The archive directory is damaged" }
            val flags = buffer.u16(position + 8)
            val method = buffer.u16(position + 10)
            val compressed = buffer.u32(position + 20)
            val size = buffer.u32(position + 24)
            val nameLength = buffer.u16(position + 28)
            val extraLength = buffer.u16(position + 30)
            val commentLength = buffer.u16(position + 32)
            val mode = unixMode(buffer.u16(position + 4), buffer.u32(position + 38))
            val localOffset = buffer.u32(position + 42).toInt()
            val nameStart = position + 46
            require(flags and 1 == 0) { "Encrypted archives are not supported" }
            require(mode == 0 || mode == MODE_FILE || mode == MODE_DIRECTORY) { "Only regular files and folders are allowed. Symbolic links are refused." }
            val name = utf8(bytes.copyOfRange(nameStart, nameStart + nameLength), "File names must be valid UTF-8")
            position = nameStart + nameLength + extraLength + commentLength
            if (name.endsWith("/") || mode == MODE_DIRECTORY) {
                require(size == 0L && isProjectPath(name.removeSuffix("/"))) { "Folder entries must be empty and use a relative path" }
                return@repeat
            }
            require(isProjectPath(name)) { "Every file needs a relative path without .. or special characters" }
            if (size > ProjectLimits.MAX_FILE_BYTES) throw ProjectLimit("Files are limited to 256 KiB")
            total += size
            if (total > ProjectLimits.MAX_PROJECT_BYTES) throw ProjectLimit("The project exceeds 8 MiB")
            require(names.add(name)) { "The archive contains the same file name more than once" }
            if (names.size > ProjectLimits.MAX_FILES) throw ProjectLimit("A project holds at most 500 files")
            val data = entryData(buffer, localOffset, method, compressed.toInt(), size.toInt())
            files += ArchivedFile(name, utf8(data, "Text files must be valid UTF-8"))
        }
        return files
    }

    private fun endRecord(buffer: ByteBuffer): Int {
        val size = buffer.limit()
        for (at in size - 22 downTo maxOf(0, size - 22 - 65_535)) if (buffer.getInt(at) == END_RECORD) return at
        throw IllegalArgumentException("The file is not a ZIP archive")
    }

    /** Unix mode from the external attributes when the archive was made on Unix; 0 when it carries no mode. */
    private fun unixMode(madeBy: Int, attributes: Long): Int =
        if (madeBy ushr 8 == UNIX_HOST) ((attributes ushr 16).toInt() and MODE_TYPE) else 0

    private fun entryData(buffer: ByteBuffer, localOffset: Int, method: Int, compressed: Int, size: Int): ByteArray {
        require(buffer.getInt(localOffset) == LOCAL_HEADER) { "File data is damaged" }
        val start = localOffset + 30 + buffer.u16(localOffset + 26) + buffer.u16(localOffset + 28)
        require(compressed >= 0 && start + compressed <= buffer.limit()) { "File data is damaged" }
        return when (method) {
            0 -> { require(compressed == size) { "Stored file sizes do not match" }; buffer.array().copyOfRange(start, start + size) }
            8 -> {
                require(size <= RATIO_EXEMPT_BYTES || compressed.toLong() * MAX_RATIO >= size) { "A file compresses too well to be text: possible zip bomb" }
                inflate(buffer.array(), start, compressed, size)
            }
            else -> throw IllegalArgumentException("Only stored and deflated files are supported")
        }
    }

    private fun inflate(bytes: ByteArray, start: Int, compressed: Int, size: Int): ByteArray {
        val inflater = Inflater(true)
        try {
            inflater.setInput(bytes, start, compressed)
            val output = ByteArray(size)
            var produced = 0
            while (produced < size && !inflater.finished()) {
                val count = inflater.inflate(output, produced, size - produced)
                if (count == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                produced += count
            }
            require(produced == size && inflater.inflate(ByteArray(1)) == 0) { "File data does not match its declared size" }
            return output
        } catch (_: DataFormatException) {
            throw IllegalArgumentException("A compressed file is damaged")
        } finally {
            inflater.end()
        }
    }

    private fun utf8(bytes: ByteArray, message: String): String = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        throw IllegalArgumentException(message)
    }

    private fun ByteBuffer.u16(at: Int): Int = getShort(at).toInt() and 0xFFFF
    private fun ByteBuffer.u32(at: Int): Long = getInt(at).toLong() and 0xFFFFFFFFL
}
