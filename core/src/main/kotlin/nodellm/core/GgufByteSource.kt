package nodellm.core

import java.io.RandomAccessFile

/** Bytes of one GGUF file, read at absolute positions: a local file, or a remote file fetched on demand. */
interface GgufByteSource {
    /** Total length of the file in bytes. */
    val length: Long

    /** Copies up to [count] bytes starting at [position] into [target]; returns the count copied, or -1 at the end of the file. */
    fun readAt(position: Long, target: ByteArray, offset: Int, count: Int): Int
}

/** Local file source for the header reader. */
class FileGgufSource(private val file: RandomAccessFile) : GgufByteSource {
    override val length: Long get() = file.length()

    override fun readAt(position: Long, target: ByteArray, offset: Int, count: Int): Int {
        file.seek(position)
        // Whole-buffer reads (the header reader's only shape) take the single-argument call, as before this interface existed.
        return if (offset == 0 && count == target.size) file.read(target) else file.read(target, offset, count)
    }
}
