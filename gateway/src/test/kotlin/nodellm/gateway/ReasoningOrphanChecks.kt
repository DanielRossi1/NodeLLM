package nodellm.gateway

/** Orphan reasoning markers: visible answers never show them, code keeps them, and a prefilled prefix ends at the first marker outside code. */
fun main() {
    val call = "<tool_call><function=web.search><parameter=query>python 3.15</parameter></function></tool_call>"
    check(QwenXmlToolParser.parse("Ora eseguo il test.</think>\n$call").let { it.text == "Ora eseguo il test." && it.reasoning == null && it.calls.size == 1 }) { "orphan closer before a call is dropped" }
    check(QwenXmlToolParser.parse("Ora eseguo il test per verificare che tutto funzioni correttamente.</think>").text == "Ora eseguo il test per verificare che tutto funzioni correttamente.") { "trailing orphan closer" }
    check(QwenXmlToolParser.parse("plan</think>\n\n$call", prefilled = true).let { it.reasoning == "plan" && it.text.isEmpty() && it.calls.size == 1 }) { "prefilled reasoning ends at its closer" }
    check(QwenXmlToolParser.parse("<think>plan</think>Done.</think>").let { it.reasoning == "plan" && it.text == "Done." }) { "explicit pair then trailing orphan" }
    check(QwenXmlToolParser.parse("Usa `</think>` qui.").text == "Usa `</think>` qui.") { "inline code closer kept" }
    check(QwenXmlToolParser.parse("Esempio:\n```\n</think>\n```\nFine.", prefilled = true).text == "Esempio:\n```\n</think>\n```\nFine.") { "fenced closer kept" }
    check(ReasoningText.removeMarkers("Intro <think>x</think> rest") == "Intro <think>x</think> rest") { "complete pair kept" }
    check(ReasoningText.stripOrphans("<think>orphan") == "orphan") { "lone opener removed" }
    check(ProtocolMarkers.strip("Done.</think>") == "Done." && ProtocolMarkers.strip("Usa `</think>`.") == "Usa `</think>`.") { "ProtocolMarkers agrees with the split" }
    // BUG the model repeated its reply across a stray closer (raw "Ciao!\n</think>\n\nCiao!"); one copy is the answer.
    val reply = "Ciao! Come posso aiutarti oggi?"
    check(ReasoningText.repeatedAcrossClose("$reply\n</think>\n\n$reply") == reply) { "verbatim repeat across a stray closer keeps one copy" }
    check(ReasoningText.repeatedAcrossClose("$reply\n</think>\n\nAltra risposta") == null) { "different halves are not collapsed" }
    check(ReasoningText.repeatedAcrossClose("<think>plan</think>$reply") == null && ReasoningText.repeatedAcrossClose(reply) == null) { "no closer, or an explicit pair, is left alone" }
    check(ReasoningText.repeatedAcrossClose("`</think>`") == null) { "a closer inside code is not a split point" }
    println("Reasoning orphan checks passed: trailing closers dropped, prefilled split at first marker, code kept verbatim")
}
