package nodellm.core

/**
 * Degrades a prompt that does not fit the window, one stage at a time, and returns the first candidate that fits:
 * A. shorten the tool results of earlier steps in the current run (largest excerpt first);
 * B. drop earlier turns, oldest first, with those results at their smallest excerpt;
 * C. drop older assistant/tool pairs of the current run, oldest first;
 * D. shorten the latest tool results. The latest user message is never removed, and the latest tool results are kept;
 * E. shorten the prose of the latest assistant message, keeping its tool calls verbatim (see [AssistantExcerpt]).
 * Every candidate is measured with the exact count, so the first fit is the least degraded one within these stages.
 */
internal class ContextDegradation(private val original: List<ChatMessage>, private val lastUser: Int, private val available: Int,
                                  private val measure: (List<ChatMessage>) -> Int) {
    private val current = original.subList(lastUser, original.size)
    /** Index in [current] of the latest assistant call; its tool results and everything after it form the latest exchange. */
    private val latestFrom = maxOf(1, original.indexOfLast { it.role == "assistant" } - lastUser)

    /**
     * Prompt with the turns from [earlier] on, earlier tool results of this run at [olderLevel], the run minus [dropped] indices,
     * latest results at [latestLevel] and the latest assistant prose at [latestProse].
     */
    private fun render(earlier: Int, olderLevel: Int, dropped: Set<Int>, latestLevel: Int, latestProse: Int = ToolResultExcerpt.UNCHANGED): List<ChatMessage> {
        val body = current.withIndex().filter { it.index !in dropped }.map { (index, message) ->
            when {
                message.role == "tool" -> ToolResultExcerpt.shorten(message, if (index < latestFrom) olderLevel else latestLevel)
                index == latestFrom -> AssistantExcerpt.shorten(message, latestProse)
                else -> message
            }
        }
        return original.subList(earlier, lastUser) + body
    }

    /** Groups of the older run: each assistant message with the tool results that follow it. */
    private fun olderGroups(): List<Set<Int>> {
        val groups = mutableListOf<MutableSet<Int>>()
        for (index in 1 until latestFrom) {
            if (current[index].role == "assistant" || groups.isEmpty()) groups += mutableSetOf(index) else groups.last() += index
        }
        return groups
    }

    /** The degraded prompt and its exact count. Throws [ContextWindowOverflow] only when no stage fits the latest exchange. */
    fun choose(): Pair<List<ChatMessage>, Int> {
        val none = ToolResultExcerpt.UNCHANGED
        val groups = olderGroups()
        val allOlder = groups.flatten().toSet()
        val cumulative = groups.runningFold(emptySet<Int>()) { acc, group -> acc + group }.drop(1)
        val candidates = sequence {
            for (level in ToolResultExcerpt.LEVELS) yield(render(0, level, emptySet(), none))
            for (start in 1..lastUser) if (ToolImageCarrier.isRequest(original[start])) yield(render(start, 0, emptySet(), none))
            for (dropped in cumulative) yield(render(lastUser, 0, dropped, none))
            for (level in ToolResultExcerpt.LEVELS) yield(render(lastUser, 0, allOlder, level))
            for (prose in ToolResultExcerpt.LEVELS) for (level in ToolResultExcerpt.LEVELS) yield(render(lastUser, 0, allOlder, level, prose))
        }
        return candidates.distinct().map { it to measure(it) }.firstOrNull { it.second <= available }
            ?: throw ContextWindowOverflow()
    }
}
