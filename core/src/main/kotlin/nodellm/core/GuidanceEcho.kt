package nodellm.core

/**
 * Output guard for per-turn guidance. A small model may copy an instruction it was given back into its answer, as a first
 * or last line (phone, MiniCpm5, 24 November). Only a whole line that matches one guidance sentence after normalization
 * (case and punctuation ignored) is removed; a line that is merely contained in a sentence is removed only when it is long
 * enough to be an echo rather than a short word such as "Sì".
 */
object GuidanceEcho {
    const val MINIMUM_PARTIAL = 24
    private val separators = Regex("[^\\p{L}\\p{N}]+")
    private val sentences: List<String> by lazy {
        val pieces = DeliberationGuidance.depth("low") + " " + DeliberationGuidance.depth("medium") + " " +
            DeliberationGuidance.depth("high") + " " + TurnTail.CODE_REMINDER + " " + TurnTail.LANGUAGE
        pieces.split(Regex("(?<=[.!?])\\s+")).map(::normalize).filter { it.isNotEmpty() }.distinct()
    }

    /** The answer without a leading or trailing line that echoes guidance; a single-line answer is never changed. */
    fun strip(answer: String): String {
        val lines = answer.split("\n")
        val content = lines.indices.filter { lines[it].isNotBlank() }
        if (content.size < 2) return answer
        val drop = setOf(content.first(), content.last()).filter { echoes(lines[it]) }.toSet()
        if (drop.isEmpty()) return answer
        return lines.filterIndexed { index, _ -> index !in drop }.joinToString("\n").trim()
    }

    fun echoes(line: String): Boolean {
        val candidate = normalize(line)
        if (candidate.isEmpty()) return false
        return sentences.any { it == candidate || (candidate.length >= MINIMUM_PARTIAL && it.contains(candidate)) }
    }

    /** Lowercase letters and digits separated by single spaces. */
    fun normalize(text: String): String = separators.replace(text.lowercase(), " ").trim()
}
