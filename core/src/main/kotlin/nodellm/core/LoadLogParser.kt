package nodellm.core

/**
 * Parses llama.cpp load-time log lines. Used as a cross-check of the llama memory breakdown and to find
 * mmap fallbacks; it never reads prompts or generated text.
 */
object LoadLogParser {
    /** Example: "load_tensors:   CPU_REPACK model buffer size =   450.00 MiB" (the name field is padded). */
    private val bufferLine = Regex("""^[A-Za-z_]+:\s+(\S+) model buffer size\s*=\s*([0-9]+(?:\.[0-9]+)?) MiB""")

    /** Buffer type name to MiB, one entry per "model buffer size" line; a repeated name keeps the last value. */
    fun bufferMiB(lines: List<String>): Map<String, Double> = lines.mapNotNull { line ->
        bufferLine.find(line.trim())?.let { match -> match.groupValues[1] to match.groupValues[2].toDouble() }
    }.toMap()

    /** Warnings that say the loader could not keep a tensor memory-mapped (for example, "mmap is not available"). */
    fun mmapFallbacks(lines: List<String>): Int = lines.count { it.contains("mmap", ignoreCase = true) && it.contains("not", ignoreCase = true) }
}
