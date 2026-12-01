package nodellm.gateway

import nodellm.core.ToolCall

/** The result of one segment: its call and the prose that follows the call's closing tag (empty when there is none). */
internal class SegmentResult(val calls: List<ToolCall>, val prose: String = "")

/**
 * Shared by the Qwen, Hermes and MiniCPM parsers. A turn's call region is cut at each call opening, so every segment is one
 * call that is judged alone. Each segment ends as a call or as a refusal, never as neither, so no broken call is dropped.
 */
internal object ToolCallSegments {
    const val MAXIMUM_CALLS = 4
    /** Refused calls kept per turn; past this the whole turn is refused, so no refusal is lost. */
    const val MAXIMUM_REFUSALS = 4
    private const val OUTSIDE = "Text outside the tool call"
    private val markup = Regex("(?i)<[\\u200B\\u2060\\uFEFF]?\\s*/?\\s*(function|tool_call|parameter)\\b")

    /** Segments from [start] to the end of [text], cut at each index of [openings] after it; each segment starts with one opening. */
    fun cut(text: String, start: Int, openings: List<Int>): List<String> {
        val cuts = (listOf(start) + openings.filter { it > start }).distinct().sorted() + text.length
        return cuts.zipWithNext { from, to -> text.substring(from, to) }
    }

    /** True when the segment stops inside a value: its last [opener] comes after its last [closer]. A call start there may be nested markup. */
    fun endsInsideValue(segment: String, opener: Regex, closer: Regex): Boolean =
        (opener.findAll(segment).lastOrNull()?.range?.first ?: -1) > (closer.findAll(segment).lastOrNull()?.range?.first ?: -1)

    /**
     * Judges every segment of [text] from [start]. [parse] gives a call or throws that call's own refusal, which never affects
     * its siblings, unless [cutMayNest] says the segment was cut inside a value that may hide nested markup: then the turn is refused.
     */
    fun judge(text: String, start: Int, openings: List<Int>, cutMayNest: (String) -> Boolean, parse: (String, Boolean) -> SegmentResult): Outcome {
        val segments = cut(text, start, openings)
        val outcome = Outcome()
        var offset = start
        segments.forEachIndexed { index, segment ->
            val insideFence = ToolCallLayout.opensFence(text.substring(0, offset))
            offset += segment.length
            val result = try { parse(segment, insideFence) } catch (error: ToolProtocolError) {
                if (index < segments.lastIndex && cutMayNest(segment)) throw error
                outcome.refuse(error)
                return@forEachIndexed
            }
            outcome.add(result.calls, result.prose)
        }
        return outcome
    }

    /**
     * The prose after a call's last tag. Blank text, fence markers included, is layout. Other text is prose only after an explicit
     * closing tag, outside fences and without call markup, so a truncated or nested call cannot hide in it; otherwise the call is refused.
     */
    fun proseAfter(tail: String, closed: Boolean, insideFence: Boolean): String {
        if (ToolCallLayout.blank(tail)) return ""
        if (!closed || insideFence || ToolCallLayout.hasFence(tail) || markup.containsMatchIn(tail)) throw ToolProtocolError(OUTSIDE)
        return tail.trim()
    }

    /** The calls and refusals of one turn, accumulated segment by segment, with the prose that stood between calls. */
    class Outcome {
        val calls = mutableListOf<ToolCall>()
        val refusals = mutableListOf<ToolProtocolError>()
        private val prose = mutableListOf<String>()

        fun add(parsed: List<ToolCall>, text: String = "") {
            calls += parsed
            if (text.isNotEmpty()) prose += text
            if (calls.size > MAXIMUM_CALLS) throw ToolProtocolError("Too many calls in one turn")
        }

        fun refuse(error: ToolProtocolError) {
            if (refusals.size >= MAXIMUM_REFUSALS) throw ToolProtocolError("Too many calls in one turn", "more than $MAXIMUM_REFUSALS refused calls")
            refusals += error
        }

        /** The visible text of the turn: the prose before the first call, then the prose after each call, in order. */
        fun visibleText(before: String): String = (listOf(before) + prose).filter { it.isNotEmpty() }.joinToString("\n")
    }
}
