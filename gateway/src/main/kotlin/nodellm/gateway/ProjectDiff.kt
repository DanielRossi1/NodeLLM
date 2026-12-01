package nodellm.gateway

/**
 * Unified-style line diff, capped at [MAX_BYTES]. Common leading and trailing lines are removed first; the changed middle
 * uses a longest-common-subsequence table when it is small, otherwise the whole middle is shown as removed and added.
 */
internal object ProjectDiff {
    const val MAX_BYTES = 8192
    private const val CONTEXT = 2
    private const val MAX_CELLS = 1_000_000

    fun unified(path: String, before: String, after: String): String {
        val ops = operations(lines(before), lines(after))
        if (ops.none { it.first != ' ' }) return ""
        val keep = BooleanArray(ops.size)
        ops.forEachIndexed { index, op ->
            if (op.first != ' ') for (near in maxOf(0, index - CONTEXT)..minOf(ops.size - 1, index + CONTEXT)) keep[near] = true
        }
        val out = StringBuilder("--- $path (before)\n+++ $path (after)\n")
        var inHunk = false; var skipped = false
        ops.forEachIndexed { index, op ->
            if (!keep[index]) { skipped = true; return@forEachIndexed }
            if (skipped && inHunk) out.append("@@\n")
            skipped = false; inHunk = true
            out.append(op.first).append(op.second).append('\n')
        }
        val bytes = out.toString().toByteArray()
        if (bytes.size <= MAX_BYTES) return out.toString()
        return String(bytes, 0, MAX_BYTES - 40, Charsets.UTF_8) + "\n... diff truncated\n"
    }

    private fun lines(text: String): List<String> = if (text.isEmpty()) emptyList() else text.split("\n")

    private fun operations(before: List<String>, after: List<String>): List<Pair<Char, String>> {
        var head = 0
        while (head < before.size && head < after.size && before[head] == after[head]) head++
        var tail = 0
        while (tail < before.size - head && tail < after.size - head && before[before.size - 1 - tail] == after[after.size - 1 - tail]) tail++
        val middleBefore = before.subList(head, before.size - tail)
        val middleAfter = after.subList(head, after.size - tail)
        val middle = if (middleBefore.size.toLong() * middleAfter.size > MAX_CELLS) {
            middleBefore.map { '-' to it } + middleAfter.map { '+' to it }
        } else sequence(middleBefore, middleAfter)
        return before.subList(0, head).map { ' ' to it } + middle + before.subList(before.size - tail, before.size).map { ' ' to it }
    }

    private fun sequence(x: List<String>, y: List<String>): List<Pair<Char, String>> {
        val width = y.size + 1
        val table = IntArray((x.size + 1) * width)
        for (i in x.size - 1 downTo 0) for (j in y.size - 1 downTo 0) {
            table[i * width + j] = if (x[i] == y[j]) table[(i + 1) * width + j + 1] + 1
                else maxOf(table[(i + 1) * width + j], table[i * width + j + 1])
        }
        val out = ArrayList<Pair<Char, String>>()
        var i = 0; var j = 0
        while (i < x.size && j < y.size) {
            when {
                x[i] == y[j] -> { out += ' ' to x[i]; i++; j++ }
                table[(i + 1) * width + j] >= table[i * width + j + 1] -> { out += '-' to x[i]; i++ }
                else -> { out += '+' to y[j]; j++ }
            }
        }
        while (i < x.size) out += '-' to x[i++]
        while (j < y.size) out += '+' to y[j++]
        return out
    }
}
