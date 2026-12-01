import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale

fun line(input: InputStream): String {
    val result = ByteArrayOutputStream()
    while (true) {
        val value = input.read()
        require(value >= 0 && result.size() < 16384) { "Missing/bounded HTTP line" }
        if (value == 10) return result.toString("US-ASCII").removeSuffix("\r")
        result.write(value)
    }
}

fun headers(input: InputStream): Map<String, String> {
    require(line(input).startsWith("HTTP/1.1 200"))
    val result = mutableMapOf<String, String>()
    while (true) {
        val next = line(input)
        if (next.isEmpty()) return result
        result[next.substringBefore(':').lowercase(Locale.ROOT)] = next.substringAfter(':').trim()
    }
}

class Chunks(private val input: InputStream) : InputStream() {
    private var remaining = 0
    private var delimiter = false
    private var ended = false
    private fun ready(): Boolean {
        if (ended) return false
        if (remaining > 0) return true
        if (delimiter) require(line(input).isEmpty())
        remaining = line(input).substringBefore(';').toInt(16)
        require(remaining >= 0)
        if (remaining == 0) { ended = true; return false }
        delimiter = true
        return true
    }
    override fun read(): Int {
        val buffer = ByteArray(1)
        return if (read(buffer, 0, 1) < 0) -1 else buffer[0].toInt() and 255
    }
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!ready()) return -1
        val count = input.read(bytes, offset, minOf(length, remaining))
        require(count > 0) { "Truncated HTTP chunk" }
        remaining -= count
        return count
    }
}
