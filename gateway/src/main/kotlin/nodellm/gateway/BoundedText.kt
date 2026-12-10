package nodellm.gateway

import java.io.File

/**
 * Reads a plain-text file as normalized text (no BOM, "\n" line ends, no leading or trailing whitespace) while keeping
 * at most [limit] + 1 characters in memory: an oversized file is rejected without being materialized.
 */
internal object BoundedText {
    /** The normalized text, or null when it is longer than [limit] characters. */
    fun read(file: File, limit: Int): String? {
        val kept = StringBuilder()
        val pending = StringBuilder()       // whitespace that is kept only if text follows it
        var previousCarriageReturn = false
        var first = true
        file.reader(Charsets.UTF_8).buffered().use { input ->
            val buffer = CharArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                for (index in 0 until count) {
                    var char = buffer[index]
                    if (first) { first = false; if (char == '\uFEFF') continue }
                    if (previousCarriageReturn) { previousCarriageReturn = false; if (char == '\n') continue }
                    if (char == '\r') { previousCarriageReturn = true; char = '\n' }
                    when {
                        !char.isWhitespace() -> {
                            if (kept.length + pending.length + 1 > limit) return null
                            kept.append(pending).append(char); pending.setLength(0)
                        }
                        kept.isEmpty() -> Unit
                        pending.length <= limit -> pending.append(char)   // beyond the limit it can only fail or be trimmed
                    }
                }
            }
        }
        return kept.toString()
    }
}
