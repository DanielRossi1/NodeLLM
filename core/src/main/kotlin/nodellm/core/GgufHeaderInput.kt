package nodellm.core

import java.io.EOFException
import java.io.RandomAccessFile

/** Small bounded read-ahead avoids a system call for every vocabulary length byte on Android. */
internal class GgufHeaderInput(private val source: GgufByteSource) {
    constructor(file: RandomAccessFile) : this(FileGgufSource(file))

    private val buffer = ByteArray(64 * 1024)
    private var start = -1L
    private var count = 0
    var filePointer = 0L; private set
    private val size = source.length
    fun length(): Long = size
    fun seek(position: Long) { require(position >= 0); filePointer = position }
    private fun available(): Int {
        if (filePointer < start || filePointer >= start + count) {
            start = filePointer
            count = source.readAt(start, buffer, 0, buffer.size)
            if (count <= 0) throw EOFException("Truncated GGUF header")
        }
        return count - (filePointer - start).toInt()
    }
    fun readUnsignedByte(): Int {
        available()
        return buffer[(filePointer++ - start).toInt()].toInt() and 255
    }
    fun readByte(): Byte = readUnsignedByte().toByte()
    fun readShort(): Short = ((readUnsignedByte() shl 8) or readUnsignedByte()).toShort()
    fun readInt(): Int = (readUnsignedByte() shl 24) or (readUnsignedByte() shl 16) or
        (readUnsignedByte() shl 8) or readUnsignedByte()
    fun readLong(): Long = (readInt().toLong() shl 32) or (readInt().toLong() and 0xffffffffL)
    fun readFully(target: ByteArray) {
        var offset = 0
        while (offset < target.size) {
            val chunk = minOf(target.size - offset, available())
            buffer.copyInto(target, offset, (filePointer - start).toInt(), (filePointer - start).toInt() + chunk)
            filePointer += chunk; offset += chunk
        }
    }
}
