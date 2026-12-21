package nodellm.gateway

/** One part of a multipart/form-data body: [bytes] is the whole request array, the content is `[start, end)`. */
class FormPart(val name: String, val filename: String?, val type: String?, val bytes: ByteArray, val start: Int, val end: Int) {
    val size: Int get() = end - start
    fun text(): String = String(bytes, start, size, Charsets.UTF_8)
}

/**
 * Minimal multipart/form-data reader (RFC 7578) for the audio routes: no dependency, no copy of file content,
 * bounded part count and header size. A malformed body throws IllegalArgumentException; nothing here executes content.
 */
object MultipartForm {
    const val MAXIMUM_PARTS = 16
    private const val MAXIMUM_HEADER_BYTES = 4096
    private val boundaryParameter = Regex("""boundary=(?:"([^"]{1,70})"|([^\s;"]{1,70}))""", RegexOption.IGNORE_CASE)
    private val crlf = byteArrayOf(13, 10)
    private val headerEnd = Finder(byteArrayOf(13, 10, 13, 10))

    fun isMultipart(contentType: String?) = contentType?.substringBefore(';')?.trim().equals("multipart/form-data", ignoreCase = true)

    fun parse(contentType: String?, body: ByteArray): List<FormPart> {
        require(isMultipart(contentType)) { "multipart/form-data is required." }
        val match = boundaryParameter.find(contentType!!) ?: throw IllegalArgumentException("The multipart boundary is missing.")
        val delimiter = "--${match.groupValues[1].ifEmpty { match.groupValues[2] }}".toByteArray(Charsets.ISO_8859_1)
        val parts = ArrayList<FormPart>()
        val start = Finder(delimiter); val boundary = Finder(crlf + delimiter)
        var at = start.indexIn(body, 0)
        require(at >= 0) { "Malformed multipart body." }
        while (true) {
            at += delimiter.size
            if (body.startsWith("--", at)) return parts // closing delimiter
            require(body.startsWith(crlf, at)) { "Malformed multipart body." }
            at += 2
            // The scan stops after the header limit, so a body without a header terminator is not searched to its end.
            val headersEnd = headerEnd.indexIn(body, at, minOf(body.size.toLong(), at.toLong() + MAXIMUM_HEADER_BYTES + 4).toInt())
            require(headersEnd >= 0 && headersEnd - at <= MAXIMUM_HEADER_BYTES) { "Malformed multipart part headers." }
            val headers = String(body, at, headersEnd - at, Charsets.UTF_8)
            val contentStart = headersEnd + 4
            val next = boundary.indexIn(body, contentStart)
            require(next >= 0) { "Malformed multipart body: the closing boundary is missing." }
            require(parts.size < MAXIMUM_PARTS) { "Too many multipart fields." }
            parts += part(headers, body, contentStart, next)
            at = next + crlf.size
        }
    }

    private fun part(headers: String, body: ByteArray, start: Int, end: Int): FormPart {
        val fields = headers.split("\r\n").mapNotNull { line -> line.indexOf(':').takeIf { it > 0 }?.let { line.substring(0, it).trim().lowercase() to line.substring(it + 1).trim() } }.toMap()
        val disposition = fields["content-disposition"] ?: throw IllegalArgumentException("A multipart field has no name.")
        require(disposition.substringBefore(';').trim().equals("form-data", ignoreCase = true)) { "Unexpected multipart disposition." }
        fun parameter(key: String) = Regex("""(?:^|;)\s*$key="([^"]*)"""", RegexOption.IGNORE_CASE).find(disposition)?.groupValues?.get(1)
        val name = parameter("name")?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("A multipart field has no name.")
        return FormPart(name, parameter("filename"), fields["content-type"], body, start, end)
    }

    private fun ByteArray.startsWith(prefix: ByteArray, at: Int) = at >= 0 && at + prefix.size <= size && prefix.indices.all { this[at + it] == prefix[it] }
    private fun ByteArray.startsWith(prefix: String, at: Int) = startsWith(prefix.toByteArray(Charsets.ISO_8859_1), at)

    /** Boyer-Moore-Horspool search: sublinear on average, and no needle position is compared more than once per window. */
    private class Finder(private val needle: ByteArray) {
        private val shift = IntArray(256) { needle.size }.also { table -> for (i in 0 until needle.size - 1) table[needle[i].toInt() and 255] = needle.size - 1 - i }
        /** First match starting in `[from, to - needle.size]`, or -1; [to] bounds the scan (exclusive end of the searched region). */
        fun indexIn(haystack: ByteArray, from: Int, to: Int = haystack.size): Int {
            val last = needle.size - 1
            var at = from
            while (at + last < to) {
                var k = last
                while (k >= 0 && haystack[at + k] == needle[k]) k--
                if (k < 0) return at
                at += shift[haystack[at + last].toInt() and 255]
            }
            return -1
        }
    }
}
