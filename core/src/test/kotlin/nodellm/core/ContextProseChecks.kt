package nodellm.core

/**
 * the Work run stopped with "The last turn and instructions do not fit".
 * Real transcript sizes: the latest assistant message was 3473 characters (prose plus one tool call), and the stage ladder
 * never shortened assistant prose. The count model is synthetic: 3200 fixed tokens for the system part and tool schemas
 * (measured 3326 prompt tokens for one short user turn), 3 characters per token, 10 per message.
 */
private val roundFortyLengths = listOf("u" to 136, "a" to 100, "t" to 224, "a" to 584, "t" to 558, "t" to 719, "a" to 106, "t" to 423,
    "a" to 879, "u" to 80, "a" to 883, "t" to 468, "t" to 590, "a" to 697, "t" to 470, "a" to 224, "t" to 590, "a" to 770, "t" to 695,
    "a" to 271, "t" to 423, "a" to 279, "t" to 595, "a" to 3473, "t" to 473)
private const val CALL = "<tool_call>\n<function=project.read_file>\n<parameter=path>\nmatematica.py\n</parameter>\n</function>\n</tool_call>"

private fun count(input: List<ChatMessage>) = 3200 + input.sumOf { 10 + (it.content.length + 2) / 3 }

/** The transcript: the latest assistant message is prose of [3473 - CALL.length] characters followed by the call. */
private fun roundForty(): List<ChatMessage> = roundFortyLengths.mapIndexed { index, (kind, length) ->
    when (kind) {
        "u" -> ChatMessage("user", "u".repeat(length))
        "t" -> ChatMessage("tool", "r".repeat(length), if (index == 24) "last" else "id$index", "project.read_file")
        else -> if (index == 23) ChatMessage("assistant", "p ".repeat(length / 2).take(length - CALL.length) + CALL)
                else ChatMessage("assistant", "a".repeat(length))
    }
}

fun main() {
    val messages = roundForty()
    check(messages.size == 25 && messages[23].content.length == 3473 && messages[23].content.endsWith(CALL)) { "fixture sizes" }
    check(count(messages) > 4096) { "prompt did not fit" }
    val fitted = RollingContext.fit(messages, 8192, 4096, count = ::count)
    check(fitted.window.promptTokensAfter in 1..4096 && fitted.window.promptTokensAfter == count(fitted.messages)) { "exact count fits" }
    check(fitted.messages.last().role == "tool" && fitted.messages.last().toolCallId == "last") { "latest tool result kept" }
    val assistant = fitted.messages[fitted.messages.size - 2]
    check(assistant.role == "assistant" && assistant.content.endsWith(CALL)) { "latest tool call kept verbatim" }
    check(assistant.content.length < 3473 && assistant.content.contains("chars omitted")) { "latest prose shortened" }
    check(fitted.messages.any { it.role == "user" && it.content.length == 80 }) { "latest user message kept" }

    // A tool call that alone exceeds the window is not prose: no stage removes it, so the request is still rejected.
    val oversized = listOf(ChatMessage("user", "Rinomina il file"), ChatMessage("assistant", "x".repeat(20) + "<tool_call>" + "y".repeat(6000) + "</tool_call>"),
        ChatMessage("tool", "ok", "id", "project.move_file"))
    val rejected = runCatching { RollingContext.fit(oversized, 8192, 4096, count = ::count) }.exceptionOrNull()
    check(rejected is ContextWindowOverflow) { "oversized call still rejected: ${rejected?.javaClass?.simpleName}" }
    println("Context prose checks passed: latest assistant prose shortens, its tool call stays verbatim, sizes fit 4096")
}
