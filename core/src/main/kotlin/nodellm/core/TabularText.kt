package nodellm.core

/**
 * Heuristic for pasted tables, used only to decide whether data tools are offered. A false negative costs one tool
 * offer (the user can attach a file); a false positive costs a few schema tokens.
 * Fenced code and code-like lines (calls, brackets, comparisons) are never table rows: a reply that repeats
 * `assert somma([1, 2, 3]) == 6` three times is code, not a table. Regression (25 November, phone).
 */
object TabularText {
    private const val LIMIT = 20_000
    private const val FENCE = "```"
    private const val CODE_MARKS = "()[]{}<>="
    private val separator = Regex("^\\s*\\|?\\s*:?-{3,}:?(\\s*\\|\\s*:?-{3,}:?)+\\s*\\|?\\s*$")
    private val delimiters = listOf(',', ';', '\t')
    private val cellSeparators = Regex("[,;\\t|]")

    /** True for a Markdown table (header row, then a separator row) or three consecutive lines with the same delimiter count (at least one, so two columns count). */
    fun present(text: String): Boolean {
        val lines = prose(text.take(LIMIT).lines())
        if (lines.indices.any { it + 1 < lines.size && lines[it].contains('|') && separator.matches(lines[it + 1]) }) return true
        return delimiters.any { delimiter -> lines.map { unquotedCount(it, delimiter) }.windowed(3).any { counts ->
            counts.all { it >= 1 } && counts.distinct().size == 1 } }
    }

    /** Fenced code and code-like lines become blank, so they break any run of rows and never count as a row. */
    private fun prose(lines: List<String>): List<String> {
        var fenced = false
        return lines.map { line ->
            when {
                line.trimStart().startsWith(FENCE) -> { fenced = !fenced; "" }
                fenced || isCodeLike(line) -> ""
                else -> line
            }
        }
    }

    /** A line whose cells mostly carry code marks: calls, brackets, assignments or comparisons. */
    private fun isCodeLike(line: String): Boolean {
        val cells = line.split(cellSeparators)
        return cells.count { cell -> CODE_MARKS.any { it in cell } } * 2 > cells.size
    }

    /** Delimiters outside double quotes, so CSV fields such as "Smith, Jo" do not change the column count. */
    private fun unquotedCount(line: String, delimiter: Char): Int {
        var quoted = false
        return line.count { char -> if (char == '"') { quoted = !quoted; false } else !quoted && char == delimiter }
    }
}
