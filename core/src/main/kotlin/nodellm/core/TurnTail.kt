package nodellm.core

import java.time.ZonedDateTime

/**
 * Per-turn guidance appended to the latest user message at prompt time. Only that turn carries a tail: earlier turns
 * render without one, so the history stays short and the prefix before the latest turn is unchanged.
 * STANDARD turns end with [LANGUAGE]: an English tail right after the user's text pulled an Italian greeting into English
 * on the phone (MiniCPM5), so each piece restates the language rule last, where a small model reads it.
 * SHORT turns get no tail at all ([shortTail]): thinking is already off and any English text after "Ciao" was imitated.
 */
object TurnTail {
    const val LANGUAGE = "Answer in the same language as the user's message above."
    const val CODE_REMINDER = "Compute with a code tool and report only its output. $LANGUAGE"
    /** The drawing hint applies only when the request has no structured output format of its own. */
    fun drawingHint(text: String, format: VisualOutputFormat, previousReply: String? = null): String =
        if (format != VisualOutputFormat.NONE) "" else VisualFormatting.hint(text).ifBlank { if (VisualFormatting.holdsDrawing(previousReply)) VisualFormatting.FOLLOW_UP else "" }
    /** The tail of a STANDARD turn; [drawingHint] is empty unless a drawing request applies, [codeTools] is true when an executor is offered, [hints] come from [TurnHints]. */
    fun render(now: ZonedDateTime, effort: String, drawingHint: String, codeTools: Boolean, hints: List<String> = emptyList()): String =
        listOf(DeliberationGuidance.depth(effort), drawingHint, if (codeTools) CODE_REMINDER else "", hints.joinToString("\n\n"), NowContext.turnNote(now))
            .filter { it.isNotBlank() }.joinToString("\n\n")
    /** A SHORT turn reaches the model as the user wrote it (null: no tail); only a time or date question adds the node clock. */
    fun shortTail(now: ZonedDateTime, text: String): String? = if (TimeQuestion.asks(text)) NowContext.turnNote(now) else null
}
