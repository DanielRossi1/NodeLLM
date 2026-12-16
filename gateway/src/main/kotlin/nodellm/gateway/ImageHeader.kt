package nodellm.gateway

import java.io.File
import java.io.RandomAccessFile

/** Dimensions and completeness read from the container bytes alone; no pixels are decoded. */
object ImageHeader {
    data class Size(val width: Int, val height: Int)
    /** Bytes of the PNG signature; the first chunk (length, type, data) follows. */
    private const val PNG_SIGNATURE = 8
    private val IEND = byteArrayOf(0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())

    /** Declared size for PNG, JPEG or WebP, or null when the header is missing or malformed. */
    fun size(file: File): Size? = runCatching {
        RandomAccessFile(file, "r").use { f ->
            val head = ByteArray(32).also { f.readFully(it, 0, minOf(32L, f.length()).toInt()) }
            when {
                head.u(0) == 0x89 && head.ascii(PNG_SIGNATURE + 4, 4) == "IHDR" -> Size(head.be32(PNG_SIGNATURE + 8), head.be32(PNG_SIGNATURE + 12))
                head.u(0) == 0xFF && head.u(1) == 0xD8 -> jpeg(f)
                head.ascii(0, 4) == "RIFF" && head.ascii(8, 4) == "WEBP" -> webp(head)
                else -> null
            }
        }
    }.getOrNull()?.takeIf { it.width > 0 && it.height > 0 }

    /** True when the stream ends where its format says: PNG IEND, JPEG EOI, WebP RIFF length. Detects truncation that decoders hide. */
    fun complete(file: File): Boolean = runCatching {
        RandomAccessFile(file, "r").use { f ->
            val length = f.length()
            val head = ByteArray(12).also { f.readFully(it) }
            when {
                head.u(0) == 0x89 -> length > 20 && ByteArray(8).also { f.seek(length - 8); f.readFully(it) }.contentEquals(IEND)
                head.u(0) == 0xFF -> { // trailing zero padding is tolerated
                    val tail = ByteArray(minOf(64L, length).toInt()).also { f.seek(length - it.size); f.readFully(it) }
                    var end = tail.size; while (end > 0 && tail[end - 1].toInt() == 0) end--
                    end >= 2 && tail.u(end - 2) == 0xFF && tail.u(end - 1) == 0xD9
                }
                else -> Integer.toUnsignedLong(head.le32(4)) + 8L <= length
            }
        }
    }.getOrDefault(false)

    private fun jpeg(f: RandomAccessFile): Size? {
        var position = 2L
        while (position + 4 <= f.length()) {
            f.seek(position)
            val marker = ByteArray(4).also { f.readFully(it) }
            if (marker.u(0) != 0xFF) return null
            val code = marker.u(1)
            if (code == 0xFF) { position++; continue }
            val length = (marker.u(2) shl 8) or marker.u(3)
            if (code in 0xC0..0xCF && code !in setOf(0xC4, 0xC8, 0xCC)) {
                val frame = ByteArray(5).also { f.readFully(it) }
                return Size((frame.u(3) shl 8) or frame.u(4), (frame.u(1) shl 8) or frame.u(2))
            }
            if (code == 0xDA || code == 0xD9 || length < 2) return null
            position += 2 + length
        }
        return null
    }

    private fun webp(head: ByteArray): Size? = when (head.ascii(12, 4)) {
        "VP8X" -> Size(head.le24(24) + 1, head.le24(27) + 1)
        "VP8L" -> if (head.u(20) != 0x2F) null else head.le32(21).let { Size((it and 0x3FFF) + 1, ((it shr 14) and 0x3FFF) + 1) }
        "VP8 " -> if (head.u(23) != 0x9D || head.u(24) != 0x01 || head.u(25) != 0x2A) null
            else Size((head.u(26) or (head.u(27) shl 8)) and 0x3FFF, (head.u(28) or (head.u(29) shl 8)) and 0x3FFF)
        else -> null
    }

    private fun ByteArray.u(i: Int) = this[i].toInt() and 255
    private fun ByteArray.ascii(i: Int, n: Int) = String(this, i, n, Charsets.US_ASCII)
    private fun ByteArray.be32(i: Int) = (u(i) shl 24) or (u(i + 1) shl 16) or (u(i + 2) shl 8) or u(i + 3)
    private fun ByteArray.le24(i: Int) = u(i) or (u(i + 1) shl 8) or (u(i + 2) shl 16)
    private fun ByteArray.le32(i: Int) = le24(i) or (u(i + 3) shl 24)
}
