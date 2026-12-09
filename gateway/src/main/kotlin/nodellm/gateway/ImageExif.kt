package nodellm.gateway

import java.io.File
import java.io.RandomAccessFile

/** Reads only the EXIF Orientation tag (1 to 8) of a JPEG; anything unreadable counts as 1 (upright). */
object ImageExif {
    fun orientation(file: File): Int = runCatching {
        RandomAccessFile(file, "r").use { f ->
            var position = 2L
            while (position + 4 <= minOf(f.length(), 1L shl 20)) {
                f.seek(position)
                val h = ByteArray(4).also { f.readFully(it) }
                val code = h[1].toInt() and 255
                val length = ((h[2].toInt() and 255) shl 8) or (h[3].toInt() and 255)
                if (h[0].toInt() != -1 || code == 0xDA || length < 2) return 1
                if (code == 0xE1 && length >= 16) return tiff(ByteArray(length - 2).also { f.readFully(it) })
                position += 2 + length
            }
            1
        }
    }.getOrDefault(1)

    private fun tiff(app1: ByteArray): Int {
        if (String(app1, 0, 6, Charsets.US_ASCII) != "Exif\u0000\u0000") return 1
        val little = app1[6].toInt() == 0x49
        fun u16(i: Int) = if (little) (app1[i].toInt() and 255) or ((app1[i + 1].toInt() and 255) shl 8)
            else ((app1[i].toInt() and 255) shl 8) or (app1[i + 1].toInt() and 255)
        fun u32(i: Int) = if (little) u16(i) or (u16(i + 2) shl 16) else (u16(i) shl 16) or u16(i + 2)
        val ifd = 6 + u32(10)
        if (ifd < 0 || ifd + 2 > app1.size) return 1
        for (n in 0 until u16(ifd)) {
            val entry = ifd + 2 + n * 12
            if (entry + 12 > app1.size) return 1
            if (u16(entry) == 0x0112) return u16(entry + 8).takeIf { it in 1..8 } ?: 1
        }
        return 1
    }
}
