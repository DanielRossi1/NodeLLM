package nodellm.gateway

import java.io.FilterInputStream
import java.io.InputStream
import java.util.Locale

/**
 * The only place the MCP reply limits are enforced: at most [limitBytes] are read from [input] in total, and no read
 * completes after [deadlineNanos]. An endless line therefore fails at the limit instead of growing in memory.
 */
internal class McpBoundedInput(input: InputStream, limitBytes: Long = TEXT_BYTES.toLong(), private val deadlineNanos: Long = Long.MAX_VALUE) : FilterInputStream(input) {
    private val limit = limitBytes
    private var left = limitBytes

    override fun read(): Int = super.read().also { if (it >= 0) spend(1) }
    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) spend(it) }

    private fun spend(bytes: Int) {
        left -= bytes
        check(left >= 0) { "MCP reply exceeds ${limitText(limit)}" }
        check(System.nanoTime() <= deadlineNanos) { "MCP reply timed out" }
    }

    companion object {
        /** Largest text of one reply (1 MiB); ordinary replies (listings, resources, prompts) are read within this alone. */
        const val TEXT_BYTES = 1 shl 20

        /** Envelope, keys and separators of one reply, beyond its text and pictures. */
        private const val JSON_ALLOWANCE_BYTES = 64 shl 10
        /** The `type` and `mimeType` members around one picture's data. */
        private const val IMAGE_MEMBER_BYTES = 256
        /**
         * One picture as it travels in a tools/call reply: its base64 text, headroom for `\/` escapes a JSON encoder may add
         * (base64 has one slash in 64 characters on average, so a sixteenth is ample), and its members.
         */
        private const val IMAGE_JSON_BYTES = ToolImage.MAXIMUM_BASE64_CHARACTERS + ToolImage.MAXIMUM_BASE64_CHARACTERS / 16 + IMAGE_MEMBER_BYTES

        /**
         * Largest tools/call reply: the text allowance, plus every picture a result keeps at its maximum size, plus the envelope.
         * Derived from the image limits so a reply carrying the maximum number of pictures is never refused for its size.
         */
        const val MAX_BYTES = TEXT_BYTES + ToolImage.MAXIMUM_PER_RESULT * IMAGE_JSON_BYTES + JSON_ALLOWANCE_BYTES

        /** The limit as the user reads it: "1 MiB", "23.7 MiB". */
        fun limitText(bytes: Long): String = String.format(Locale.ROOT, "%.1f", bytes / MEBIBYTE.toDouble()).removeSuffix(".0") + " MiB"

        /** UTF-8 length of [text], counted without encoding it, so a refused reply is never copied. */
        fun utf8Length(text: CharSequence): Long {
            var bytes = 0L
            for (char in text) bytes += when {
                char.code < 0x80 -> 1
                char.code < 0x800 -> 2
                Character.isSurrogate(char) -> 2
                else -> 3
            }
            return bytes
        }

        private const val MEBIBYTE = 1L shl 20
    }
}
