package nodellm.gateway

import nodellm.core.ToolCall

/** [reasoning] is the explicit `<think>` block, shown to the user only: never re-executed or treated as instructions.
 *  [notes] maps a call id to a one-line remark for its tool result (for example characters replaced before parsing).
 *  [refusals] are the client-safe reasons of call segments refused next to valid calls; those calls never run. */
/** [protocol] is the dialect the calls were parsed in, set only when the parser knows it (see [MiniCpmDialects]). */
data class ModelTurn(val text: String, val calls: List<ToolCall>, val reasoning: String? = null, val notes: Map<String, List<String>> = emptyMap(),
                     val protocol: String? = null, val refusals: List<String> = emptyList())
/** [reason] is the precise internal cause for master diagnostics; [message] is the only text a client may see. */
class ToolProtocolError(message: String, val reason: String = message) : IllegalArgumentException(message) { val clientMessage = message }

/**
 * Parses MiniCPM XML calls. Prose may precede a call on the same line or inside a Markdown fence, and fence markers may
 * surround calls. Each `<function name=` opening starts a call that is judged alone: it closes at `</function>`, or implicitly
 * after its last complete `<param>`. A broken call is refused with its own reason while valid siblings still run.
 */
object MiniCpmToolParser {
    private val callStart = XmlTagSpacing.callStart
    private val callEnd = XmlTagSpacing.callEnd
    private val parameterOpen = Regex("<[ \\t]*param(?:eter)?\\s")
    private val parameterClose = Regex("</[ \\t]*param(?:eter)?[ \\t]*>")
    private const val MAXIMUM_ENDS = 8

    /** One way a segment may close: the text to parse, the text after it (must be blank), and the refusal when that text is not. */
    private class Candidate(val clean: String, val rest: String, val restError: ToolProtocolError)
    private class Parsed(val call: ToolCall, val replaced: Int)

    fun parse(output: String, prefilled: Boolean = false, scope: String = ""): ModelTurn {
        if (output.toByteArray().size > 131_072) throw ToolProtocolError("Tool response too large")
        val ids = ToolCallIds(scope)
        val (text, reasoning) = ToolTurnText.split(output, prefilled)
        val first = callStart.find(text)?.range?.first ?: return ModelTurn(text, emptyList(), reasoning)
        val segments = ToolCallSegments.cut(text, first, callStart.findAll(text).map { it.range.first }.toList())
        val outcome = ToolCallSegments.Outcome()
        val notes = mutableMapOf<String, List<String>>()
        segments.forEachIndexed { index, segment ->
            val parsed = try { call(segment, ids) } catch (error: ToolProtocolError) {
                if (index < segments.lastIndex && ToolCallSegments.endsInsideValue(segment, parameterOpen, parameterClose)) {
                    throw ToolProtocolError(error.clientMessage, error.reason)
                }
                outcome.refuse(error)
                return@forEachIndexed
            }
            outcome.add(listOf(parsed.call))
            if (parsed.replaced > 0) notes[parsed.call.id] = listOf("${parsed.replaced} control characters were replaced with U+FFFD in this call's arguments.")
        }
        if (outcome.calls.isEmpty()) throw outcome.refusals.first()
        return ModelTurn(ToolCallLayout.prose(text.substring(0, first)), outcome.calls, reasoning, notes, refusals = outcome.refusals.map { it.clientMessage })
    }

    /** Each `</function>` in turn (a value may contain that text), then the implicit end; the first candidate that parses wins. */
    private fun call(segment: String, ids: ToolCallIds): Parsed {
        val explicit = callEnd.findAll(segment).take(MAXIMUM_ENDS).map { end ->
            val cut = end.range.last + 1
            Candidate(segment.substring(0, cut), segment.substring(cut), ToolProtocolError("Text outside the XML call"))
        }.toList()
        var failure: ToolProtocolError? = null
        for (candidate in explicit + listOfNotNull(implicit(segment))) {
            try { return parsed(candidate, ids) } catch (error: ToolProtocolError) { failure = failure ?: error }
        }
        throw failure ?: ToolProtocolError("Invalid or truncated XML call", "no </function> closes the call")
    }

    /** The call ends after its last `</param>`; a value truncated after that point leaves non-blank text and is refused. */
    private fun implicit(segment: String): Candidate? {
        val end = parameterClose.findAll(segment).lastOrNull()?.range?.last?.plus(1) ?: return null
        return Candidate(segment.substring(0, end) + "</function>", segment.substring(end),
            ToolProtocolError("Invalid or truncated XML call", "no </function>, and text follows the last complete parameter"))
    }

    private fun parsed(candidate: Candidate, ids: ToolCallIds): Parsed {
        if (!ToolCallLayout.blank(candidate.rest)) throw candidate.restError
        val (clean, replaced) = XmlCharacters.replaceInvalid(XmlTagSpacing.normalize(candidate.clean))
        val calls = MiniCpmXmlCall.parse(clean, ids)
        return Parsed(calls.singleOrNull() ?: throw ToolProtocolError("Invalid or truncated XML call", "${calls.size} calls in one segment"), replaced)
    }
}
