package nodellm.gateway

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** ZIP bytes built exactly as named: hostile names are passed through unchanged. */
internal fun zipOf(entries: List<Pair<String, ByteArray>>, names: Charset = Charsets.UTF_8): ByteArray {
    val output = ByteArrayOutputStream()
    ZipOutputStream(output, names).use { zip ->
        for ((name, data) in entries) { zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry() }
    }
    return output.toByteArray()
}

/** Rewrites central-directory fields of the entry called [name]: version made by, external attributes, declared size. */
internal fun patchEntry(bytes: ByteArray, name: String, madeBy: Int? = null, attributes: Long? = null, size: Int? = null): ByteArray {
    val copy = bytes.copyOf()
    val buffer = ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN)
    val signature = byteArrayOf(0x50, 0x4b, 0x01, 0x02)
    for (at in 0..copy.size - 46) {
        if (!copy.copyOfRange(at, at + 4).contentEquals(signature)) continue
        val length = buffer.getShort(at + 28).toInt() and 0xFFFF
        if (String(copy, at + 46, length, Charsets.UTF_8) != name) continue
        madeBy?.let { buffer.putShort(at + 4, it.toShort()) }
        attributes?.let { buffer.putInt(at + 38, it.toInt()) }
        size?.let { buffer.putInt(at + 24, it) }
        return copy
    }
    error("No entry named $name")
}

/** Deterministic pseudo-random lowercase text: compresses poorly, so it reaches the size quotas honestly. */
internal fun noisyText(bytes: Int, seed: Long): ByteArray {
    val random = java.util.Random(seed)
    return ByteArray(bytes) { ('a'.code + random.nextInt(26)).toByte() }
}

internal fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

/** Two entries whose names are then made identical byte-for-byte (same length), as a hostile tool would write them. */
internal fun zipWithDuplicateName(name: String, first: ByteArray, second: ByteArray): ByteArray {
    val other = "z".repeat(name.length - 4) + ".txt"
    val bytes = zipOf(listOf(name to first, other to second))
    val from = other.toByteArray(); val to = name.toByteArray()
    val copy = bytes.copyOf()
    for (at in 0..copy.size - from.size) if (copy.copyOfRange(at, at + from.size).contentEquals(from)) to.copyInto(copy, at)
    return copy
}
