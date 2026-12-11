package nodellm.gateway

/** BUG-024: earlier turns lose their reasoning also when the template prefilled `<think>` (no opening tag in the output). */
fun main() {
    // History (strip): unchanged behaviour for explicit blocks, plain text and unclosed reasoning.
    check(ReasoningText.strip("<think>\nlong plan\n</think>\n\nAnswer") == "Answer")
    check(ReasoningText.strip("Plain") == "Plain" && ReasoningText.strip("<think>cut") == "" && ReasoningText.strip("  <think>cut") == "")
    // Prefilled reasoning (Bonsai): the output begins inside the block; the engine's budget close is "\n</think>\n\n".
    check(ReasoningText.strip("I should compute 12+18 first.\n</think>\n\nThe total is 30.") == "The total is 30.")
    check(ReasoningText.strip("plan\n</think>\n\n<tool_call>\n{\"name\":\"x\"}\n</tool_call>") == "<tool_call>\n{\"name\":\"x\"}\n</tool_call>")
    // Same cut as the templates, after the LAST closing tag, and idempotent for previous() of a later run.
    check(ReasoningText.strip("a</think>b</think>Answer") == "Answer")
    val once = ReasoningText.strip("r\n</think>\n\nFinal answer")
    check(ReasoningText.strip(once) == once && once == "Final answer")
    // Visible answer (driver fallback): the parser's rule, first closing tag of a reasoning prefix, nothing else dropped.
    check(ReasoningText.answer("plan\n</think>\n\nUse it to close.", prefilled = true) == "Use it to close.")
    check(ReasoningText.answer("plan\n</think>\n\nUse it to close.") == "plan\n\n\nUse it to close.") { "no split without an opening or prefill" }
    check(ReasoningText.answer("Intro <think>x</think> rest") == "Intro <think>x</think> rest")
    check(ReasoningText.answer("<think>cut") == "" && ReasoningText.answer("Plain") == "Plain")
    // The parser and the visible fallback agree on every output, prefilled or explicit.
    for (raw in listOf("plan\n</think>\n\nThe total is 30.", "<think>p</think>\nAnswer", "Intro <think>x</think> rest", "a</think>b</think>c", "Plain"))
        check(QwenXmlToolParser.parse(raw).text == ReasoningText.answer(raw)) { "parser and fallback differ for: $raw" }
    // Transport effect: eight prefilled turns of ~4000 characters of reasoning no longer count toward the 32000 cap.
    val turn = "x".repeat(4000) + "\n</think>\n\nShort answer."
    val history = (1..8).flatMap { listOf(nodellm.core.ChatMessage("user", "Q$it"), nodellm.core.ChatMessage("assistant", ReasoningText.strip(turn))) } +
        nodellm.core.ChatMessage("user", "Next")
    check(nodellm.core.ContextTransport.tail(history).removedMessages == 0) { "stripped history fits the transport" }
    check(ReasoningText.answer("x" + "<think>".repeat(2000)) == "x") { "unmatched opening tags are dropped in linear time" }
    check(ReasoningText.removeMarkers("a<think>r</think>b<think>c") == "a<think>r</think>bc") { "paired markers kept, lone opening dropped" }
    println("Reasoning text checks passed: history as templates, visible answer as the parser, idempotent, transport budget")
}
