package nodellm.gateway

import java.io.ByteArrayOutputStream
import java.util.GregorianCalendar
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** One text file of a project as stored in an archive: its relative path and its complete UTF-8 text. */
internal class ArchivedFile(val path: String, val text: String)

/** Quotas for projects and their archives. Import applies the same rules as a single file write, to the whole project. */
internal object ProjectLimits {
    const val MAX_FILES = 500
    const val MAX_FILE_BYTES = 262_144
    const val MAX_PROJECT_BYTES = 8_388_608
    /** Compressed archive size. Incompressible text of a full project must re-import its own export: the project total plus
     *  1 MiB for deflate framing and the per-entry ZIP headers (500 entries). The uncompressed total stays bounded by
     *  [MAX_PROJECT_BYTES] and the ratio guard while reading. */
    const val MAX_ARCHIVE_BYTES = MAX_PROJECT_BYTES + 1_048_576
    /** Files plus folder entries: folders are implicit in paths, so the count only bounds the directory parse. */
    const val MAX_ARCHIVE_ENTRIES = 600
    /** A stored file record is JSON, and each byte may become a six-character backslash-u escape: the cap covers that worst case. */
    const val MAX_FILE_RECORD_BYTES = MAX_FILE_BYTES * 6 + 4_096

    fun validate(files: List<ArchivedFile>) {
        if (files.size > MAX_FILES) throw ProjectLimit("A project holds at most 500 files")
        val paths = files.map { it.path }
        require(paths.all(::isProjectPath)) { "Every file needs a relative path without .. or special characters" }
        require(paths.toSet().size == paths.size) { "The archive contains the same file name more than once" }
        require(paths.none { path -> paths.any { other -> other != path && other.startsWith("$path/") } }) { "A file conflicts with a folder path" }
        var total = 0L
        for (file in files) {
            val size = utf8Length(file.text)
            if (size > MAX_FILE_BYTES) throw ProjectLimit("Files are limited to 256 KiB")
            require('\u0000' !in file.text) { "Text files cannot contain NUL" }
            total += size
        }
        if (total > MAX_PROJECT_BYTES) throw ProjectLimit("The project exceeds 8 MiB")
    }

    /** UTF-8 byte count without copying the text; a lone surrogate counts as the one byte that Java's encoder writes for it. */
    fun utf8Length(text: String): Int {
        var bytes = 0
        var index = 0
        while (index < text.length) {
            val character = text[index]
            when {
                character.code < 0x80 -> bytes += 1
                character.code < 0x800 -> bytes += 2
                Character.isHighSurrogate(character) && index + 1 < text.length && Character.isLowSurrogate(text[index + 1]) -> {
                    bytes += 4
                    index++
                }
                Character.isSurrogate(character) -> bytes += 1
                else -> bytes += 3
            }
            index++
        }
        return bytes
    }
}

/** ZIP form of a Work project: UTF-8 names, relative paths, and the same bytes for the same files. */
internal object ProjectArchive {
    private val FIXED_TIME = GregorianCalendar(1980, 0, 1, 0, 0, 0).timeInMillis

    fun write(files: List<ArchivedFile>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output, Charsets.UTF_8).use { zip ->
            for (file in files.sortedBy { it.path }) {
                zip.putNextEntry(ZipEntry(file.path).apply { time = FIXED_TIME })
                zip.write(file.text.toByteArray())
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    /** Strict read and full validation; throws [ProjectLimit] for quotas and IllegalArgumentException for anything unsafe. */
    fun read(bytes: ByteArray): List<ArchivedFile> {
        if (bytes.size > ProjectLimits.MAX_ARCHIVE_BYTES) throw ProjectLimit("Archives are limited to 9 MiB")
        return ProjectZipReader.read(bytes).also { ProjectLimits.validate(it) }
    }
}
