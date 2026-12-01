package nodellm.gateway

/**
 * Keeps one tool output within the byte limit of the run protocol. Oversized output keeps its beginning and end, split on UTF-8
 * boundaries, and the omitted middle is named in a marker, so a large result never fails the run.
 */
internal object ToolOutputLimit {
    const val MAX_BYTES = 32768
    const val TRUNCATED_KEY = "truncated"
    const val OMITTED_KEY = "omittedBytes"

    /** Returns [execution] unchanged when it fits; otherwise a truncated copy with metadata [TRUNCATED_KEY] and [OMITTED_KEY]. */
    fun fit(execution: ToolExecution, maxBytes: Int = MAX_BYTES): ToolExecution {
        val bytes = execution.output.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return execution
        // The marker is sized for the full output length, the largest count it can name, so the total never exceeds maxBytes.
        val budget = maxBytes - marker(bytes.size).toByteArray(Charsets.UTF_8).size
        val headLength = boundaryBefore(bytes, budget / 2)
        val tailStart = boundaryAfter(bytes, bytes.size - (budget - headLength))
        val omitted = tailStart - headLength
        val text = String(bytes, 0, headLength, Charsets.UTF_8) + marker(omitted) + String(bytes, tailStart, bytes.size - tailStart, Charsets.UTF_8)
        return execution.copy(output = text, metadata = execution.metadata + mapOf(TRUNCATED_KEY to true, OMITTED_KEY to omitted))
    }

    fun marker(omitted: Int): String = "\n\n[output truncated: $omitted bytes omitted]\n\n"

    /** Largest index not above [index] that starts a UTF-8 character. */
    private fun boundaryBefore(bytes: ByteArray, index: Int): Int {
        var end = index.coerceIn(0, bytes.size)
        while (end > 0 && end < bytes.size && isContinuation(bytes[end])) end--
        return end
    }

    /** Smallest index not below [index] that starts a UTF-8 character. */
    private fun boundaryAfter(bytes: ByteArray, index: Int): Int {
        var start = index.coerceIn(0, bytes.size)
        while (start < bytes.size && isContinuation(bytes[start])) start++
        return start
    }

    private fun isContinuation(byte: Byte): Boolean = (byte.toInt() and 0xC0) == 0x80
}
