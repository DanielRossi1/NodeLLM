package nodellm.gateway

import nodellm.core.ToolCall
import java.util.UUID

/**
 * One Qwen3.5 call: the text from its `<tool_call>` (or straight from `<function=`, which Qwen3.5 and Qwen3-Coder also emit) up to
 * the next call start or the end of output. The closing `</function>` and `</tool_call>` are optional, because a new call start
 * closes the previous one implicitly; every parameter must still close with `</parameter>`, so a truncated value never parses.
 * Without the `<tool_call>` wrapper the call must close with `</function>`, so a bare `<function=` mention in prose never runs.
 * Prose after an explicitly closed call is kept as text; see [ToolCallSegments.proseAfter].
 */
internal object QwenCallBlock {
    private val block = Regex("""\s*+(?:<tool_call>\s*+)?<function=([a-z][a-z0-9_.]{0,63})>\s*+((?:<parameter=[a-z][a-z0-9_]{0,63}>(?:(?!</parameter>)[\s\S])*+</parameter>\s*+)*+)(</function>)?\s*+(?:</tool_call>)?""")
    private const val INVALID = "Invalid or truncated tool call"
    private const val MARKUP = "no <function=NAME> whose parameters all close with </parameter>"
    private val parameter = Regex("""<parameter=([a-z][a-z0-9_]{0,63})>(.*?)</parameter>""", RegexOption.DOT_MATCHES_ALL)

    /** Parses one segment into a call and its trailing prose; any failure is this call's own refusal and never affects its siblings. */
    fun parse(segment: String, insideFence: Boolean): SegmentResult {
        val match = block.matchAt(segment, 0) ?: throw ToolProtocolError(INVALID, MARKUP)
        val parameters = match.groupValues[2]
        val tail = segment.substring(match.range.last + 1)
        val closed = match.groupValues[3].isNotEmpty()
        if (parameters.isEmpty() && !ToolCallLayout.blank(tail)) throw ToolProtocolError(INVALID, MARKUP)
        if (!closed && !segment.startsWith("<tool_call>")) throw ToolProtocolError(INVALID, MARKUP)
        val prose = ToolCallSegments.proseAfter(tail, closed = closed, insideFence = insideFence)
        // No argument at all is a complete call: an unknown name is then reported as unavailable, and a known one as missing fields.
        val values = parameter.findAll(parameters).map { it.groupValues[1] to value(it.groupValues[2]) }.toList()
        if (values.size > 4) throw ToolProtocolError("At most four string arguments are allowed")
        if (values.map { it.first }.distinct().size != values.size) throw ToolProtocolError("Duplicate parameter")
        return SegmentResult(listOf(ToolCall(UUID.randomUUID().toString(), match.groupValues[1], values.toMap())), prose)
    }

    /** The template writes each value between newlines; exactly one leading and one trailing newline are not part of it. */
    private fun value(raw: String) = raw.removePrefix("\n").removeSuffix("\n")
}
