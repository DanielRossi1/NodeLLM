package nodellm.gateway

/**
 * Diagnostic line for the project frame of a sandbox run (native/sandbox-modules.h): the entry path, the number of project files and
 * at most [MAX_NAMES] of their paths. File contents are never included. The phone logs it in debuggable builds only.
 */
object SandboxFrameLog {
    const val MAX_NAMES = 20
    private const val SPACE = ' '.code.toByte()
    private const val NEWLINE = '\n'.code.toByte()

    fun describe(language: String, frame: String): String {
        val records = parse(frame.toByteArray(Charsets.UTF_8)) ?: return "Sandbox run: language=$language frame=unreadable"
        if (records.isEmpty()) return "Sandbox run: language=$language entry=none modules=0 names=[]"
        val names = records.drop(1).map { it.first }
        val shown = names.take(MAX_NAMES).joinToString(",")
        val more = if (names.size > MAX_NAMES) ",..." else ""
        return "Sandbox run: language=$language entry=${records.first().second} modules=${names.size} names=[$shown$more]"
    }

    /** (name, source) per record, or null when the frame is malformed. */
    private fun parse(bytes: ByteArray): List<Pair<String, String>>? {
        val records = mutableListOf<Pair<String, String>>()
        var cursor = 0
        while (cursor < bytes.size) {
            val (nameLength, afterName) = number(bytes, cursor, SPACE) ?: return null
            val (sourceLength, afterSource) = number(bytes, afterName, NEWLINE) ?: return null
            val sourceStart = afterSource + nameLength
            if (sourceStart + sourceLength > bytes.size) return null
            records += String(bytes, afterSource, nameLength, Charsets.UTF_8) to String(bytes, sourceStart, sourceLength, Charsets.UTF_8)
            cursor = sourceStart + sourceLength
        }
        return records
    }

    /** A decimal number ending at [terminator]: its value and the index after the terminator. */
    private fun number(bytes: ByteArray, start: Int, terminator: Byte): Pair<Int, Int>? {
        var at = start
        var value = 0
        while (at < bytes.size && bytes[at] >= '0'.code.toByte() && bytes[at] <= '9'.code.toByte()) {
            if (value > 100_000_000) return null
            value = value * 10 + (bytes[at] - '0'.code.toByte())
            at++
        }
        return if (at == start || at >= bytes.size || bytes[at] != terminator) null else value to at + 1
    }
}
